package com.businessos.onboarding;

import com.businessos.support.AbstractIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.sql.DriverManager;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class OpeningIntegrationTest extends AbstractIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void previewDoesNotPostAndApplyMakesRealInventoryAndSeparateDebtsExactlyOnce() throws Exception {
        var owner = owner();
        var supplier = entity(owner, "/suppliers", Map.of("nameAr", "مورد"));
        var customer = entity(owner, "/sales/customers", Map.of("nameAr", "عميل"));
        var product = product(owner);
        var request = Map.of("branchId", owner.branch(),
                "inventory", List.of(stock(product, 5)),
                "receivables", List.of(Map.of("partyId", customer, "amount", 90, "reference", "OPEN-AR-1",
                        "dueDate", "2027-01-15")),
                "payables", List.of(Map.of("partyId", supplier, "amount", 44, "reference", "OPEN-AP-1")));
        var preview = submit(owner, "preview", request, null);
        assertThat(preview.getResponse().getStatus()).isEqualTo(200);
        assertThat(data(preview).get("inventoryValue").decimalValue()).isEqualByComparingTo("62.5");
        assertThat(data(preview).path("batchId").isNull() || data(preview).path("batchId").isMissingNode()).isTrue();
        mvc.perform(get("/api/v1/inventory/balances").param("branchId", owner.branch())
                        .header("Authorization", auth(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));

        var posted = submit(owner, "apply", request, "initial-v1");
        assertThat(posted.getResponse().getStatus()).isEqualTo(201);
        assertThat(data(posted).get("batchId").asText()).isNotBlank();
        assertThat(data(submit(owner, "apply", request, "initial-v1"))).isEqualTo(data(posted));
        assertThat(submit(owner, "apply", request, "initial-v2").getResponse().getStatus()).isEqualTo(409);
        assertThat(submit(owner, "apply", Map.of("branchId", owner.branch(), "inventory", List.of(stock(product, 7))),
                "initial-v1").getResponse().getStatus()).isEqualTo(409);

        mvc.perform(get("/api/v1/opening-balances").param("branchId", owner.branch())
                        .header("Authorization", auth(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.receivables[0].outstanding").value(90))
                .andExpect(jsonPath("$.data.receivables[0].dueDate").value("2027-01-15"))
                .andExpect(jsonPath("$.data.payables[0].outstanding").value(44));
        mvc.perform(get("/api/v1/suppliers").header("Authorization", auth(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].currentBalance").value(44));
        mvc.perform(get("/api/v1/inventory/balances").param("branchId", owner.branch())
                        .header("Authorization", auth(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].quantityOnHand").value(5))
                .andExpect(jsonPath("$.data[0].weightedAvgCost").value(12.5));
        try (var conn = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var sql = conn.prepareStatement("""
                  SELECT (SELECT count(*) FROM cash_movements WHERE branch_id=?),
                         (SELECT count(*) FROM wholesale_sales WHERE branch_id=?),
                         (SELECT count(*) FROM purchase_invoices WHERE branch_id=?)
                  """)) {
            for (int n = 1; n <= 3; n++) sql.setObject(n, UUID.fromString(owner.branch()));
            try (var row = sql.executeQuery()) {
                assertThat(row.next()).isTrue();
                for (int n = 1; n <= 3; n++) assertThat(row.getInt(n)).isZero();
            }
        }
    }

    @Test
    void rejectsCrossTenantRowsAndUnauthorizedUsersWithoutLeavingUnappliedRecords() throws Exception {
        var owner = owner();
        var other = owner();
        var ownProduct = product(owner);
        var foreignCustomer = entity(other, "/sales/customers", Map.of("nameAr", "عميل خارجي"));
        var request = Map.of("branchId", owner.branch(), "inventory", List.of(stock(ownProduct, 1)),
                "receivables", List.of(Map.of("partyId", foreignCustomer, "amount", 90, "reference", "FOREIGN")));
        assertThat(submit(owner, "apply", request, "cross-party").getResponse().getStatus()).isEqualTo(404);
        mvc.perform(get("/api/v1/inventory/balances").param("branchId", owner.branch())
                        .header("Authorization", auth(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));
        assertThat(submit(other, "preview", request, null).getResponse().getStatus()).isEqualTo(404);

        String email = "opening-clerk-" + UUID.randomUUID() + "@example.test";
        entity(owner, "/memberships", Map.of("email", email, "initialPassword", "Opening!1234",
                "fullName", "Inventory Clerk", "role", "ROLE_INVENTORY_CLERK", "branchIds", List.of(owner.branch()),
                "defaultBranchId", owner.branch()));
        var clerk = data(mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("identifier", email, "password", "Opening!1234"))))
                .andExpect(status().isOk()).andReturn());
        assertThat(submit(new Owner(clerk.get("accessToken").asText(), owner.branch()), "preview", request, null)
                .getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void concurrentDifferentKeysCannotApplyTwoOpeningBatchesToOneBranch() throws Exception {
        var owner = owner();
        var product = product(owner);
        var request = Map.of("branchId", owner.branch(), "inventory", List.of(stock(product, 2)));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var responses = pool.invokeAll(List.<Callable<Integer>>of(
                    () -> submit(owner, "apply", request, "opening-a").getResponse().getStatus(),
                    () -> submit(owner, "apply", request, "opening-b").getResponse().getStatus()));
            assertThat(List.of(responses.get(0).get(), responses.get(1).get())).containsExactlyInAnyOrder(201, 409);
        }
        mvc.perform(get("/api/v1/inventory/balances").param("branchId", owner.branch())
                        .header("Authorization", auth(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].quantityOnHand").value(2));
    }

    @Test
    void appliesBulkOpeningStockAboveOldTwoHundredRowLimit() throws Exception {
        var owner = owner();
        var products = new ArrayList<Map<String, ?>>();
        try (var conn = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var sql = conn.prepareStatement("""
                    INSERT INTO products (id,tenant_id,sku,name_ar,unit_of_measure,selling_price)
                    SELECT ?,tenant_id,?,'صنف افتتاحي','PIECE',15 FROM branches WHERE id=?
                    """)) {
            for (int n = 0; n < 325; n++) {
                UUID product = UUID.randomUUID();
                sql.setObject(1, product);
                sql.setString(2, "BULK-" + n);
                sql.setObject(3, UUID.fromString(owner.branch()));
                sql.addBatch();
                products.add(stock(product.toString(), 2));
            }
            assertThat(sql.executeBatch()).hasSize(325);
        }
        var request = Map.of("branchId", owner.branch(), "inventory", products);
        var preview = submit(owner, "preview", request, null);
        assertThat(preview.getResponse().getStatus()).isEqualTo(200);
        assertThat(data(preview).path("inventoryCount").asInt()).isEqualTo(325);
        var result = submit(owner, "apply", request, "bulk");
        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        assertThat(data(result).path("inventoryValue").decimalValue()).isEqualByComparingTo("8125");
    }

    @Test
    void openingReceivableCollectsCashWithoutSalesAndRejectsOverpaymentAndReplay() throws Exception {
        var owner = owner();
        var customer = entity(owner, "/sales/customers", Map.of("nameAr", "عميل"));
        var applied = submit(owner, "apply", Map.of("branchId", owner.branch(), "receivables",
                List.of(Map.of("partyId", customer, "amount", 90, "reference", "OPEN-AR-CASH"))), "batch");
        assertThat(applied.getResponse().getStatus()).isEqualTo(201);
        var saved = mvc.perform(get("/api/v1/opening-balances").param("branchId", owner.branch())
                .header("Authorization", auth(owner))).andExpect(status().isOk()).andReturn();
        var id = data(saved).path("receivables").get(0).path("id").asText();
        var first = payment(owner, id, 30, "receipt-v1");
        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        assertThat(data(first).path("receivable").path("outstanding").decimalValue()).isEqualByComparingTo("60");
        assertThat(data(payment(owner, id, 30, "receipt-v1"))).isEqualTo(data(first));
        assertThat(payment(owner, id, 61, "receipt-v2").getResponse().getStatus()).isEqualTo(409);
        mvc.perform(get("/api/v1/opening-balances/receivables/{id}/payments", id).param("branchId", owner.branch())
                .header("Authorization", auth(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].amount").value(30));
        var other = owner();
        assertThat(payment(other, id, 20, "receipt-v1").getResponse().getStatus()).isEqualTo(404);
        try (var conn = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var sql = conn.prepareStatement("""
                      SELECT (SELECT sum(signed_amount) FROM cash_movements WHERE branch_id=?),
                             (SELECT count(*) FROM wholesale_sales WHERE branch_id=?)
                      """)) {
            sql.setObject(1, UUID.fromString(owner.branch()));
            sql.setObject(2, UUID.fromString(owner.branch()));
            try (var result = sql.executeQuery()) {
                assertThat(result.next()).isTrue();
                assertThat(result.getBigDecimal(1)).isEqualByComparingTo("30");
                assertThat(result.getInt(2)).isZero();
            }
        }
    }

    private MvcResult payment(Owner owner, String id, int amount, String key) throws Exception {
        return mvc.perform(post("/api/v1/opening-balances/receivables/{id}/payments", id)
                .header("Authorization", auth(owner)).header("X-Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(
                        Map.of("branchId", owner.branch(), "amount", amount, "method", "CASH")))).andReturn();
    }

    private MvcResult submit(Owner owner, String action, Map<String, ?> request, String key) throws Exception {
        var builder = post("/api/v1/opening-balances/" + action).header("Authorization", auth(owner))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request));
        if (key != null) builder.header("X-Idempotency-Key", key);
        return mvc.perform(builder).andReturn();
    }

    private String product(Owner owner) throws Exception {
        return entity(owner, "/products", Map.of("sku", "A1", "nameAr", "الصنف",
                "unitOfMeasure", "PIECE", "defaultCostPrice", 10, "sellingPrice", 15));
    }

    private String entity(Owner owner, String path, Map<String, ?> request) throws Exception {
        return create(path, owner.token(), request).path("id").asText();
    }

    private Owner owner() throws Exception {
        String token = create("/auth/register", null, Map.of("email", "opening-" + UUID.randomUUID() + "@example.test",
                "password", "Opening!1234", "fullName", "Opening Owner")).get("selectionToken").asText();
        var tenant = create("/tenants", token, Map.of("businessNameAr", "أرصدة افتتاحية"));
        return new Owner(tenant.get("accessToken").asText(), tenant.get("accessibleBranches").get(0).get("id").asText());
    }

    private JsonNode create(String path, String token, Map<String, ?> payload) throws Exception {
        var builder = post("/api/v1" + path).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(payload));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return data(mvc.perform(builder).andExpect(status().isCreated()).andReturn());
    }

    private JsonNode data(MvcResult response) throws Exception {
        return json.readTree(response.getResponse().getContentAsString()).path("data");
    }

    private static Map<String, ?> stock(String product, int quantity) {
        return Map.of("productId", product, "quantity", quantity, "unitCost", 12.5);
    }

    private static String auth(Owner owner) { return "Bearer " + owner.token(); }
    private record Owner(String token, String branch) {}
}
