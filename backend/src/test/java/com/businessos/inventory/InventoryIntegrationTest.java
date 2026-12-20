package com.businessos.inventory;

import com.businessos.support.AbstractIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InventoryIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @DisplayName("Branch WAC math, inter-branch transfer, decimal rules, idempotency & concurrent oversell protection")
    void wacTransferIdempotencyAndConcurrency() throws Exception {
        // Setup owner, 2 branches, 2 products (PIECE and KG)
        String email = "inv_" + UUID.randomUUID().toString().substring(0, 6) + "@example.com";
        String sel = register(email);
        JsonNode tenantData = createTenant(sel, "مخازن النصر");
        String token = tenantData.get("accessToken").asText();
        String branch1 = tenantData.get("accessibleBranches").get(0).get("id").asText();

        String branch2 = createBranch(token, "BR-02", "فرع الإسكندرية");
        String pieceProd = createProduct(token, "TEA-250", "شاي العروسة 250 جم", "PIECE", 30.00, 40.00);
        String kgProd = createProduct(token, "SUGAR-KG", "سكر سائب", "KG", 25.00, 32.00);

        // 1. Decimal quantity rejected for PIECE product
        mockMvc.perform(post("/api/v1/inventory/receipt")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "branchId", branch1,
                                "productId", pieceProd,
                                "quantity", 1.5,
                                "unitCost", 30.00
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("DECIMAL_QUANTITY_NOT_ALLOWED"));

        // 2. Receipt #1: 10 units @ 30 EGP -> WAC = 30.0000
        String receiptKey = "rec-" + UUID.randomUUID();
        mockMvc.perform(post("/api/v1/inventory/receipt")
                        .header("Authorization", "Bearer " + token)
                        .header("X-Idempotency-Key", receiptKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "branchId", branch1,
                                "productId", pieceProd,
                                "quantity", 10,
                                "unitCost", 30.00
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.balanceAfter").value(10))
                .andExpect(jsonPath("$.data.wacAfter").value(30));

        // Duplicate idempotent retry returns cached result without doubling stock!
        mockMvc.perform(post("/api/v1/inventory/receipt")
                        .header("Authorization", "Bearer " + token)
                        .header("X-Idempotency-Key", receiptKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "branchId", branch1,
                                "productId", pieceProd,
                                "quantity", 10,
                                "unitCost", 30.00
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.balanceAfter").value(10));

        // 3. Receipt #2: 10 units @ 40 EGP -> WAC = (10*30 + 10*40) / 20 = 35.0000
        mockMvc.perform(post("/api/v1/inventory/receipt")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "branchId", branch1,
                                "productId", pieceProd,
                                "quantity", 10,
                                "unitCost", 40.00
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.balanceAfter").value(20))
                .andExpect(jsonPath("$.data.wacAfter").value(35));

        // 4. Transfer 6 units from Branch 1 -> Branch 2 (out @ 35, Branch 2 WAC becomes 35)
        mockMvc.perform(post("/api/v1/inventory/transfer")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "fromBranchId", branch1,
                                "toBranchId", branch2,
                                "productId", pieceProd,
                                "quantity", 6
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outMovement.balanceAfter").value(14))
                .andExpect(jsonPath("$.data.inMovement.balanceAfter").value(6))
                .andExpect(jsonPath("$.data.inMovement.wacAfter").value(35));

        // 5. Concurrent issue race test on KG product: seed 5.0 kg -> fire 5 concurrent issues of 2.0 kg each.
        // Only 2 can succeed (total 4.0 kg issued, 1.0 kg left); 3 MUST fail with 409 INSUFFICIENT_STOCK!
        mockMvc.perform(post("/api/v1/inventory/receipt")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "branchId", branch1,
                                "productId", kgProd,
                                "quantity", 5.0,
                                "unitCost", 25.0
                        ))))
                .andExpect(status().isOk());

        ExecutorService pool = Executors.newFixedThreadPool(5);
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            tasks.add(() -> mockMvc.perform(post("/api/v1/inventory/issue")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "branchId", branch1,
                                    "productId", kgProd,
                                    "quantity", 2.0,
                                    "spoilage", false
                            ))))
                    .andReturn().getResponse().getStatus());
        }
        List<Future<Integer>> futures = pool.invokeAll(tasks);
        pool.shutdown();

        long successes = 0;
        long conflicts = 0;
        for (Future<Integer> f : futures) {
            int s = f.get();
            if (s == 200) successes++;
            else if (s == 409) conflicts++;
        }
        assertThat(successes).isEqualTo(2);
        assertThat(conflicts).isEqualTo(3);

        // Verify exact remaining KG balance is 1.0000
        MvcResult balRes = mockMvc.perform(get("/api/v1/inventory/balances")
                        .header("Authorization", "Bearer " + token)
                        .param("branchId", branch1)
                        .param("query", "SUGAR-KG"))
                .andExpect(status().isOk())
                .andReturn();
        BigDecimal remaining = new BigDecimal(objectMapper.readTree(balRes.getResponse().getContentAsString())
                .get("data").get(0).get("quantityOnHand").asText());
        assertThat(remaining).isEqualByComparingTo("1.0000");
    }

    private String register(String email) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email, "password", "Pass!1234", "fullName", "Owner"))))
                .andExpect(status().isCreated()).andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("data").get("selectionToken").asText();
    }

    private JsonNode createTenant(String selToken, String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/tenants")
                        .header("Authorization", "Bearer " + selToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("businessNameAr", name))))
                .andExpect(status().isCreated()).andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("data");
    }

    private String createBranch(String token, String code, String nameAr) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/branches")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("code", code, "nameAr", nameAr, "mainBranch", false))))
                .andExpect(status().isCreated()).andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("data").get("id").asText();
    }

    private String createProduct(String token, String sku, String nameAr, String uom, double cost, double price) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/products")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "sku", sku,
                                "nameAr", nameAr,
                                "unitOfMeasure", uom,
                                "defaultCostPrice", cost,
                                "sellingPrice", price,
                                "minStockThreshold", 5
                        ))))
                .andExpect(status().isCreated()).andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("data").get("id").asText();
    }
}
