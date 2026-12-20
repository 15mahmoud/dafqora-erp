package com.businessos.catalog;

import com.businessos.support.AbstractIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CatalogIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @DisplayName("Category & Product CRUD, Arabic search, barcode lookup, uniqueness & tenant isolation")
    void catalogLifecycleAndIsolation() throws Exception {
        String tokenA = registerAndCreateTenant("catA_" + UUID.randomUUID().toString().substring(0, 6) + "@example.com", "متجر أ");
        String tokenB = registerAndCreateTenant("catB_" + UUID.randomUUID().toString().substring(0, 6) + "@example.com", "متجر ب");

        // Create category in Tenant A
        MvcResult catRes = mockMvc.perform(post("/api/v1/categories")
                        .header("Authorization", "Bearer " + tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "nameAr", "ألبان وأجبان",
                                "nameEn", "Dairy"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String categoryId = objectMapper.readTree(catRes.getResponse().getContentAsString())
                .get("data").get("id").asText();

        // Create decimal-qty product (KG) and integer product (PIECE)
        mockMvc.perform(post("/api/v1/products")
                        .header("Authorization", "Bearer " + tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.ofEntries(
                                Map.entry("categoryId", categoryId),
                                Map.entry("sku", "CHEESE-001"),
                                Map.entry("barcode", "6221000001001"),
                                Map.entry("nameAr", "جبنة بيضاء ملح خفيف"),
                                Map.entry("nameEn", "White Cheese"),
                                Map.entry("unitOfMeasure", "KG"),
                                Map.entry("defaultCostPrice", 95.50),
                                Map.entry("sellingPrice", 125.00),
                                Map.entry("taxRate", 14.00),
                                Map.entry("taxInclusive", true),
                                Map.entry("minStockThreshold", 5.000)
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.allowDecimalQty").value(true))
                .andExpect(jsonPath("$.data.categoryNameAr").value("ألبان وأجبان"));

        // Duplicate barcode rejected
        mockMvc.perform(post("/api/v1/products")
                        .header("Authorization", "Bearer " + tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "sku", "CHEESE-002",
                                "barcode", "6221000001001",
                                "nameAr", "منتج مكرر الباركود",
                                "unitOfMeasure", "PIECE",
                                "defaultCostPrice", 10,
                                "sellingPrice", 15
                        ))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("DUPLICATE_BARCODE"));

        // Arabic search works
        mockMvc.perform(get("/api/v1/products")
                        .header("Authorization", "Bearer " + tokenA)
                        .param("query", "جبنة")
                        .param("activeOnly", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].sku").value("CHEESE-001"));

        // Barcode lookup works for Tenant A
        mockMvc.perform(get("/api/v1/products/barcode/6221000001001")
                        .header("Authorization", "Bearer " + tokenA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nameAr").value("جبنة بيضاء ملح خفيف"));

        // Cross-tenant isolation: Tenant B cannot see Tenant A product or use Tenant A categoryId
        mockMvc.perform(get("/api/v1/products/barcode/6221000001001")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/v1/products")
                        .header("Authorization", "Bearer " + tokenB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "categoryId", categoryId,
                                "sku", "CHEESE-001",
                                "nameAr", "نفس الكود في منشأة أخرى",
                                "unitOfMeasure", "PIECE",
                                "defaultCostPrice", 10,
                                "sellingPrice", 15
                        ))))
                .andExpect(status().isNotFound()); // categoryId belongs to Tenant A -> hidden by RLS
    }

    @Test
    void bulkImportIsAtomicWhenSecondProductConflicts() throws Exception {
        String token = registerAndCreateTenant("bulk-" + UUID.randomUUID() + "@example.com", "مخزن");
        var existing = Map.of("sku", "C-EXIST", "nameAr", "صنف موجود", "unitOfMeasure", "PIECE",
                "defaultCostPrice", 10, "sellingPrice", 15);
        var fresh = Map.of("sku", "C-FRESH", "nameAr", "صنف جديد", "unitOfMeasure", "PIECE",
                "defaultCostPrice", 20, "sellingPrice", 30);
        mockMvc.perform(post("/api/v1/products").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(existing)))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/v1/products/bulk").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("rows", List.of(fresh, existing)))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("DUPLICATE_SKU"));
        mockMvc.perform(get("/api/v1/products").header("Authorization", "Bearer " + token).param("query", "C-FRESH"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(0));
        mockMvc.perform(post("/api/v1/products/bulk").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("rows", List.of(fresh)))))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.createdCount").value(1));
    }

    private String registerAndCreateTenant(String email, String businessName) throws Exception {
        MvcResult reg = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email,
                                "password", "Pass!1234",
                                "fullName", "Owner"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String sel = objectMapper.readTree(reg.getResponse().getContentAsString())
                .get("data").get("selectionToken").asText();

        MvcResult ten = mockMvc.perform(post("/api/v1/tenants")
                        .header("Authorization", "Bearer " + sel)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("businessNameAr", businessName))))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(ten.getResponse().getContentAsString())
                .get("data").get("accessToken").asText();
    }
}
