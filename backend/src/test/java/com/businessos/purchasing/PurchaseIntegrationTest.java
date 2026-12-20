package com.businessos.purchasing;

import com.businessos.support.AbstractIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PurchaseIntegrationTest extends AbstractIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void receiptCreatesStockAndPayableOnceAndAllocatesPartialQuantity() throws Exception {
        var owner = owner("موزّع أ");
        String supplier = supplier(owner, "مورد أساسي");
        String product = product(owner, "SKU-42");
        JsonNode order = order(owner, supplier, product, "PO-42");
        String orderId = order.get("id").asText();
        String lineId = order.get("lines").get(0).get("id").asText();

        assertThat(order.get("status").asText()).isEqualTo("OPEN");
        assertThat(order.get("orderedTotal").decimalValue()).isEqualByComparingTo("114");
        assertSupplierBalance(owner, supplier, 0);
        mvc.perform(get("/api/v1/inventory/balances").param("branchId", owner.branch())
                        .header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));

        var partial = receipt(owner, orderId, lineId, "partial-1", "SUP-42-A", 6);
        assertThat(partial.getResponse().getStatus()).isEqualTo(201);
        assertThat(data(partial).get("status").asText()).isEqualTo("PARTIAL");
        assertThat(data(partial).get("receivedTotal").decimalValue()).isEqualByComparingTo("68.4");
        assertThat(data(partial).get("lines").get(0).get("receivedQuantity").decimalValue()).isEqualByComparingTo("6");

        var replay = receipt(owner, orderId, lineId, "partial-1", "SUP-42-A", 6);
        assertThat(replay.getResponse().getStatus()).isEqualTo(201);
        assertThat(data(replay)).isEqualTo(data(partial));
        assertSupplierBalance(owner, supplier, 68.4);
        assertInventoryQuantity(owner, 6);

        assertThat(receipt(owner, orderId, lineId, "partial-1", "SUP-42-B", 4).getResponse().getStatus())
                .isEqualTo(409); // Reuse same retry key for distinct operation.

        var over = receipt(owner, orderId, lineId, "over-1", "SUP-42-B", 5);
        assertThat(over.getResponse().getStatus()).isEqualTo(409);
        assertThat(json.readTree(over.getResponse().getContentAsString()).at("/error/code").asText())
                .isEqualTo("RECEIPT_EXCEEDS_ORDER");
        assertSupplierBalance(owner, supplier, 68.4);
        assertInventoryQuantity(owner, 6);

        var finalReceipt = receipt(owner, orderId, lineId, "partial-2", "SUP-42-B", 4);
        assertThat(finalReceipt.getResponse().getStatus()).isEqualTo(201);
        assertThat(data(finalReceipt).get("status").asText()).isEqualTo("RECEIVED");
        assertThat(data(finalReceipt).get("receipts").size()).isEqualTo(2);
        assertThat(data(finalReceipt).get("receivedTotal").decimalValue()).isEqualByComparingTo("114");
        assertSupplierBalance(owner, supplier, 114);
        assertInventoryQuantity(owner, 10);

        var other = owner("موزّع ب");
        mvc.perform(get("/api/v1/purchases/" + orderId).param("branchId", owner.branch())
                        .header("Authorization", "Bearer " + other.token()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/purchases/" + orderId).param("branchId", other.branch())
                        .header("Authorization", "Bearer " + other.token()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/suppliers").header("Authorization", "Bearer " + other.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void concurrentReceiptsOfSameOrderCannotOverReceive() throws Exception {
        var owner = owner("مخزن اختبار");
        String supplier = supplier(owner, "مورد متعدد");
        JsonNode order = order(owner, supplier, product(owner, "SKU-RACE"), "PO-RACE");
        String id = order.get("id").asText();
        String line = order.get("lines").get(0).get("id").asText();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = pool.invokeAll(List.<Callable<Integer>>of(
                    () -> receipt(owner, id, line, "race-a", "RACE-A", 7).getResponse().getStatus(),
                    () -> receipt(owner, id, line, "race-b", "RACE-B", 7).getResponse().getStatus()));
            assertThat(List.of(results.get(0).get(), results.get(1).get())).containsExactlyInAnyOrder(201, 409);
        }
        assertSupplierBalance(owner, supplier, 79.8);
        assertInventoryQuantity(owner, 7);
    }

    @Test
    void branchClerkCannotReceiveAcrossBranchesOrCreateSupplier() throws Exception {
        var owner = owner("مخزن وفروع");
        var otherBranch = doPost("/api/v1/branches", owner.token(),
                Map.of("code", "BR-02", "nameAr", "الفرع الثاني")).get("id").asText();
        var second = new Owner(owner.token(), otherBranch);
        var supplier = supplier(owner, "مورد");
        var purchase = order(second, supplier, product(owner, "BRANCH-SKU"), "PO-BRANCH");
        var id = purchase.get("id").asText();
        var line = purchase.get("lines").get(0).get("id").asText();
        String email = "clerk_" + UUID.randomUUID() + "@example.test";
        doPost("/api/v1/memberships", owner.token(), Map.of("email", email, "initialPassword", "Clerk!1234",
                "fullName", "Inventory Clerk", "role", "ROLE_INVENTORY_CLERK", "branchIds", List.of(owner.branch()),
                "defaultBranchId", owner.branch()));
        String clerkToken = data(mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("identifier", email, "password", "Clerk!1234"))))
                .andExpect(status().isOk()).andReturn()).get("accessToken").asText();

        mvc.perform(get("/api/v1/purchases").param("branchId", otherBranch)
                        .header("Authorization", "Bearer " + clerkToken))
                .andExpect(status().isForbidden());
        var deniedReceipt = receipt(new Owner(clerkToken, otherBranch), id, line, "clerk", "DENIED", 2);
        assertThat(deniedReceipt.getResponse().getStatus()).isEqualTo(403);
        mvc.perform(post("/api/v1/suppliers").header("Authorization", "Bearer " + clerkToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("nameAr", "مورد بلا صلاحية"))))
                .andExpect(status().isForbidden());
        assertSupplierBalance(owner, supplier, 0);
    }

    private void assertInventoryQuantity(Owner owner, int expected) throws Exception {
        mvc.perform(get("/api/v1/inventory/balances").param("branchId", owner.branch())
                        .header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].quantityOnHand").value(expected));
    }

    private void assertSupplierBalance(Owner owner, String supplier, double expected) throws Exception {
        mvc.perform(get("/api/v1/suppliers").header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(supplier))
                .andExpect(jsonPath("$.data[0].currentBalance").value(expected));
    }

    private MvcResult receipt(Owner owner, String order, String line, String key, String invoice, int quantity)
            throws Exception {
        return mvc.perform(post("/api/v1/purchases/{id}/receipts", order)
                        .header("Authorization", "Bearer " + owner.token())
                        .header("X-Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "branchId", owner.branch(), "invoiceNumber", invoice,
                                "lines", List.of(Map.of("lineId", line, "quantity", quantity))))))
                .andReturn();
    }

    private JsonNode order(Owner owner, String supplier, String product, String number) throws Exception {
        return doPost("/api/v1/purchases", owner.token(), Map.of(
                "branchId", owner.branch(), "supplierId", supplier, "orderNumber", number,
                "lines", List.of(Map.of("productId", product, "quantity", 10, "unitCost", 10, "taxRate", 14))));
    }

    private String product(Owner owner, String sku) throws Exception {
        return doPost("/api/v1/products", owner.token(), Map.of("sku", sku, "nameAr", "الصنف",
                "unitOfMeasure", "PIECE", "defaultCostPrice", 10, "sellingPrice", 12)).get("id").asText();
    }

    private String supplier(Owner owner, String name) throws Exception {
        return doPost("/api/v1/suppliers", owner.token(), Map.of("nameAr", name)).get("id").asText();
    }

    private Owner owner(String name) throws Exception {
        String selection = doPost("/api/v1/auth/register", null, Map.of(
                "email", "po_" + UUID.randomUUID() + "@example.test", "password", "Purchase!1234", "fullName", "Owner"))
                .get("selectionToken").asText();
        var tenant = doPost("/api/v1/tenants", selection, Map.of("businessNameAr", name));
        return new Owner(tenant.get("accessToken").asText(),
                tenant.get("accessibleBranches").get(0).get("id").asText());
    }

    private JsonNode doPost(String path, String token, Map<String, ?> payload) throws Exception {
        var builder = post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return data(mvc.perform(builder).andExpect(status().isCreated()).andReturn());
    }

    private JsonNode data(MvcResult response) throws Exception {
        return json.readTree(response.getResponse().getContentAsString()).get("data");
    }

    private record Owner(String token, String branch) {}
}
