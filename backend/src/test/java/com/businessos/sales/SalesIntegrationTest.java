package com.businessos.sales;

import com.businessos.support.AbstractIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SalesIntegrationTest extends AbstractIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void postsSaleCollectsAndReturns_withoutDuplicateOrCrossTenantEffects() throws Exception {
        var a=setup();
        var b=setup();
        String customer=result(send("/api/v1/sales/customers",a.token(),Map.of("nameAr","عميل جملة"),null),201).get("id").asText();
        String product=result(send("/api/v1/products",a.token(),Map.of(
                "sku","WHOLESALE-1", "nameAr","صندوق", "unitOfMeasure","PIECE",
                "sellingPrice", 200, "defaultCostPrice", 110),null),201).get("id").asText();
        send("/api/v1/inventory/receipt",a.token(),Map.of("branchId",a.branch(),"productId",product,"quantity",60,"unitCost",110),key())
                .andExpect(status().isOk());
        var request=Map.of("branchId",a.branch(),"customerId",customer,"items",
                List.of(Map.of("productId",product,"quantity",20,"unitPrice",200)));
        send("/api/v1/sales",a.token(),request,null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_KEY_REQUIRED"));
        String saleKey=key();
        var sale=result(send("/api/v1/sales",a.token(),request,saleKey),201);
        var id=sale.get("id").asText();
        var line=sale.get("items").get(0).get("id").asText();
        assertAmount(sale,"totalAmount","4000");
        assertAmount(sale,"dueAmount","4000");
        assertThat(result(send("/api/v1/sales",a.token(),request,saleKey),201).get("id").asText()).isEqualTo(id);
        assertBalance(a,"40");

        mvc.perform(get("/api/v1/sales/"+id).header("Authorization","Bearer "+b.token()))
                .andExpect(status().isNotFound());
        send("/api/v1/sales/"+id+"/payments",b.token(),Map.of("amount",2,"method","CASH"),key())
                .andExpect(status().isNotFound());

        String payKey=key();
        var pay=Map.of("amount",2000,"method","CASH");
        assertAmount(result(send("/api/v1/sales/"+id+"/payments",a.token(),pay,payKey),200),"dueAmount","2000");
        assertAmount(result(send("/api/v1/sales/"+id+"/payments",a.token(),pay,payKey),200),"paidAmount","2000");
        send("/api/v1/sales/"+id+"/payments",a.token(),Map.of("amount",1,"method","CASH"),payKey)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_KEY_REUSE"));
        send("/api/v1/sales/"+id+"/payments",a.token(),Map.of("amount",2001,"method","CASH"),key())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("PAYMENT_EXCEEDS_DUE"));

        String returnKey=key();
        var ret=Map.of("reason","منتج صالح رجع", "items",List.of(Map.of("lineId",line,"quantity",2)));
        var afterReturn=result(send("/api/v1/sales/"+id+"/returns",a.token(),ret,returnKey),200);
        assertAmount(afterReturn,"returnedAmount","400");
        assertAmount(afterReturn,"dueAmount","1600");
        assertAmount(result(send("/api/v1/sales/"+id+"/returns",a.token(),ret,returnKey),200),"dueAmount","1600");
        assertBalance(a,"42");
        send("/api/v1/sales/"+id+"/returns",a.token(),
                Map.of("reason","رد", "items",List.of(Map.of("lineId",line,"quantity",10))),key())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("CASH_REFUND_REQUIRED"));
        assertBalance(a,"42");

        var oversized=Map.of("branchId",a.branch(),"customerId",customer,"items",
                List.of(Map.of("productId",product,"quantity",100,"unitPrice",200)));
        send("/api/v1/sales",a.token(),oversized,key()).andExpect(status().isConflict());
        assertBalance(a,"42");
        var list=result(mvc.perform(get("/api/v1/sales").param("branchId",a.branch()).header("Authorization","Bearer "+a.token())),200);
        assertThat(list.size()).isEqualTo(1);

        // Independently verify the real runtime PostgreSQL role, without the API filters.
        try (Connection conn = DriverManager.getConnection(POSTGRES.getJdbcUrl(), APP_USER, APP_PASS)) {
            conn.setAutoCommit(false);
            assertVisibleSaleCount(conn, id, 0);
            setTenant(conn,b.tenant());
            assertVisibleSaleCount(conn, id, 0);
            setTenant(conn,a.tenant());
            assertVisibleSaleCount(conn, id, 1);
            try (var sql = conn.prepareStatement("""
                    SELECT (SELECT COUNT(*) FROM payment_allocations WHERE target_id=?) AS allocations,
                           (SELECT COUNT(*) FROM cash_movements WHERE branch_id=? AND reference_type='SALE_PAYMENT') AS movements,
                           (SELECT current_balance FROM cash_accounts WHERE branch_id=? AND is_default) AS balance
                    """)) {
                sql.setObject(1, UUID.fromString(id));
                sql.setObject(2, UUID.fromString(a.branch()));
                sql.setObject(3, UUID.fromString(a.branch()));
                try (var rows=sql.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getLong("allocations")).isEqualTo(1);
                    assertThat(rows.getLong("movements")).isEqualTo(1);
                    assertThat(rows.getBigDecimal("balance")).isEqualByComparingTo("2000");
                }
            }
            conn.rollback();
        }
    }

    @Test
    void pricesCartonsPerCustomerAndOnlyPostsConfirmedDelivery() throws Exception {
        var a = setup();
        var b = setup();
        String customer = result(send("/api/v1/sales/customers",a.token(),Map.of("nameAr","عميل توزيع"),null),201).get("id").asText();
        String product = result(send("/api/v1/products",a.token(),Map.of(
                "sku","BOX-1","nameAr","علبة","unitOfMeasure","PIECE","sellingPrice",200,"defaultCostPrice",100),null),201).get("id").asText();
        String packaging = "/api/v1/sales/products/"+product+"/packaging";
        String pricing = "/api/v1/sales/customers/"+customer+"/prices/"+product;
        modify(packaging,b.token(),Map.of("unitsPerCarton",12)).andExpect(status().isNotFound());
        modify(pricing,b.token(),Map.of("unitPrice",150)).andExpect(status().isNotFound());
        result(modify(packaging,a.token(),Map.of("unitsPerCarton",12)),200);
        assertAmount(result(modify(pricing,a.token(),Map.of("unitPrice",150)),200),"unitPrice","150");
        send("/api/v1/inventory/receipt",a.token(),Map.of("branchId",a.branch(),"productId",product,"quantity",20,"unitCost",100),key())
                .andExpect(status().isOk());
        var fractional = Map.of("branchId",a.branch(),"customerId",customer,
                "items",List.of(Map.of("productId",product,"quantity",new BigDecimal("1.5"),"unit","CARTON")),"fulfillment","DEFERRED");
        send("/api/v1/sales",a.token(),fractional,key()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("FRACTIONAL_CARTON"));

        var order = Map.of("branchId",a.branch(),"customerId",customer,
                "items",List.of(Map.of("productId",product,"quantity",2,"unit","CARTON")),"fulfillment","DEFERRED");
        var created = result(send("/api/v1/sales",a.token(),order,key()),201);
        String id = created.get("id").asText(), line = created.get("items").get(0).get("id").asText();
        String deliveryPath = "/api/v1/sales/"+id+"/deliveries";
        assertAmount(created,"totalAmount","0");
        assertAmount(created,"orderedAmount","3600");
        assertAmount(created.get("items").get(0),"quantity","24");
        assertAmount(created.get("items").get(0),"unitPrice","1800");
        assertThat(created.get("deliveryStatus").asText()).isEqualTo("PENDING");
        assertBalance(a,"20");

        send("/api/v1/sales/"+id+"/payments",a.token(),Map.of("amount",1,"method","CASH"),key())
                .andExpect(status().isConflict());
        send("/api/v1/sales/"+id+"/returns",a.token(),
                Map.of("items",List.of(Map.of("lineId",line,"quantity",1)),"reason","لم يسلم"),key())
                .andExpect(status().isConflict());
        result(modify(packaging,a.token(),Map.of("unitsPerCarton",6)),200);
        result(modify(pricing,a.token(),Map.of("unitPrice",180)),200);

        String deliveryKey = key();
        var first = Map.of("items",List.of(Map.of("lineId",line,"quantity",12)));
        send(deliveryPath,b.token(),first,deliveryKey).andExpect(status().isNotFound());
        var partial = result(send(deliveryPath,a.token(),first,deliveryKey),200);
        assertThat(partial.get("deliveryStatus").asText()).isEqualTo("PARTIAL");
        assertAmount(partial,"totalAmount","1800");
        assertAmount(partial.get("items").get(0),"deliveredQuantity","12");
        assertBalance(a,"8");
        assertAmount(result(send(deliveryPath,a.token(),first,deliveryKey),200),"totalAmount","1800");
        assertBalance(a,"8");
        send(deliveryPath,a.token(),first,key()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("INSUFFICIENT_STOCK"));
        assertBalance(a,"8");

        send("/api/v1/inventory/receipt",a.token(),Map.of("branchId",a.branch(),"productId",product,"quantity",12,"unitCost",150),key())
                .andExpect(status().isOk());
        var done = result(send(deliveryPath,a.token(),first,key()),200);
        assertThat(done.get("deliveryStatus").asText()).isEqualTo("DELIVERED");
        assertAmount(done,"totalAmount","3600");
        assertAmount(done.get("items").get(0),"unitsPerCarton","12");
        assertBalance(a,"8");
        send(deliveryPath,a.token(),first,key()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("DELIVERY_EXCEEDS_ORDER"));

        var ret = Map.of("items",List.of(Map.of("lineId",line,"quantity",13)),"reason","رجوع");
        var afterReturn = result(send("/api/v1/sales/"+id+"/returns",a.token(),ret,key()),200);
        assertAmount(afterReturn,"returnedAmount","1950");
        assertAmount(afterReturn,"dueAmount","1650");
        assertBalance(a,"21");
    }

    @Test
    void branchCreditCountsPendingOrdersAndRecordsAuthorizedOverrideOnlyOnce() throws Exception {
        var a = setup();
        var b = setup();
        String customer = result(send("/api/v1/sales/customers",a.token(),Map.of("nameAr","عميل ائتمان"),null),201).get("id").asText();
        String product = result(send("/api/v1/products",a.token(),Map.of(
                "sku","CREDIT-1","nameAr","علبة","unitOfMeasure","PIECE","sellingPrice",125,"defaultCostPrice",100),null),201).get("id").asText();
        String credit = "/api/v1/sales/customers/"+customer+"/credit?branchId="+a.branch();
        modify(credit,b.token(),Map.of("creditLimit",200)).andExpect(status().is4xxClientError());
        modify(credit,a.token(),Map.of()).andExpect(status().isBadRequest());
        assertAmount(result(modify(credit,a.token(),Map.of("creditLimit",200)),200),"creditLimit","200");
        var request = Map.of("branchId",a.branch(),"customerId",customer,"fulfillment","DEFERRED",
                "items",List.of(Map.of("productId",product,"quantity",1)));
        assertAmount(result(send("/api/v1/sales",a.token(),request,key()),201),"dueAmount","0");
        send("/api/v1/sales",a.token(),request,key()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("CREDIT_LIMIT_EXCEEDED"));
        var override = new java.util.HashMap<String,Object>(request);
        override.put("creditOverrideReason","اتفقنا مع العميل على التحصيل الأسبوعي");
        String key = key();
        String sale = result(send("/api/v1/sales",a.token(),override,key),201).get("id").asText();
        assertThat(result(send("/api/v1/sales",a.token(),override,key),201).get("id").asText()).isEqualTo(sale);
        assertAmount(result(mvc.perform(get(credit).header("Authorization","Bearer "+a.token())),200),"exposure","250");
        try (Connection conn = DriverManager.getConnection(POSTGRES.getJdbcUrl(), APP_USER, APP_PASS)) {
            conn.setAutoCommit(false);
            setTenant(conn,a.tenant());
            try (var sql=conn.prepareStatement("SELECT exposure_before,exposure_after,reason FROM wholesale_credit_overrides WHERE sale_id=?")) {
                sql.setObject(1,UUID.fromString(sale));
                try (var rows=sql.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getBigDecimal("exposure_before")).isEqualByComparingTo("125");
                    assertThat(rows.getBigDecimal("exposure_after")).isEqualByComparingTo("250");
                    assertThat(rows.getString("reason")).isEqualTo(override.get("creditOverrideReason"));
                    assertThat(rows.next()).isFalse();
                }
            }
            conn.rollback();
        }
    }

    private ResultActions modify(String path, String token, Object body) throws Exception {
        return mvc.perform(put(path).header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)));
    }

    private static void setTenant(Connection conn,String tenant) throws Exception {
        try (var sql=conn.prepareStatement("SELECT set_config('app.current_tenant_id',?,true)")) {
            sql.setString(1,tenant);
            sql.execute();
        }
    }

    private static void assertVisibleSaleCount(Connection conn,String sale,int expected) throws Exception {
        try (var sql=conn.prepareStatement("SELECT count(*) FROM wholesale_sales WHERE id=?")) {
            sql.setObject(1,UUID.fromString(sale));
            try (var rows=sql.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getLong(1)).isEqualTo(expected);
            }
        }
    }

    private static void assertAmount(JsonNode scope,String field,String expected) {
        assertThat(new BigDecimal(scope.get(field).asText())).isEqualByComparingTo(expected);
    }

    private void assertBalance(Workspace workspace,String balance) throws Exception {
        var view=result(mvc.perform(get("/api/v1/inventory/balances").param("branchId",workspace.branch())
                .header("Authorization","Bearer "+workspace.token())),200);
        assertAmount(view.get(0),"quantityOnHand",balance);
    }

    private Workspace setup() throws Exception {
        var reg=result(send("/api/v1/auth/register",null,Map.of(
                "email","sale_"+UUID.randomUUID()+"@example.com", "password","Pass!1234", "fullName","Owner"),null),201);
        var ten=result(send("/api/v1/tenants",reg.get("selectionToken").asText(),
                Map.of("businessNameAr","موزع تجريبي "+UUID.randomUUID()),null),201);
        return new Workspace(ten.get("accessToken").asText(),ten.get("accessibleBranches").get(0).get("id").asText(),ten.get("activeTenant").get("tenantId").asText());
    }

    private ResultActions send(String path,String bearer,Object data,String key) throws Exception {
        var req=post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(data));
        if (bearer != null) req.header("Authorization","Bearer "+bearer);
        if (key != null) req.header("X-Idempotency-Key",key);
        return mvc.perform(req);
    }

    private JsonNode result(ResultActions actions,int code) throws Exception {
        return json.readTree(actions.andExpect(status().is(code)).andReturn().getResponse().getContentAsString()).get("data");
    }

    private static String key() { return UUID.randomUUID().toString(); }
    private record Workspace(String token,String branch,String tenant) {}
}
