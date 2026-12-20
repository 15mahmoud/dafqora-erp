package com.businessos.branch;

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

class BranchAndMembershipIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @DisplayName("Branch CRUD, main branch protection, membership permissions, branch IDOR & deactivation")
    void branchAndMembershipAuthorizationWorkflow() throws Exception {
        // 1. Register Owner A & create Tenant A
        String ownerEmail = "ownerA_" + UUID.randomUUID().toString().substring(0, 6) + "@example.com";
        String selToken = registerAndGetSelectionToken(ownerEmail, "Pass!1234", "المالك أ");
        JsonNode tenantAData = createTenant(selToken, "شركة الفتح");
        String ownerToken = tenantAData.get("accessToken").asText();
        String mainBranchId = tenantAData.get("accessibleBranches").get(0).get("id").asText();

        // Update tenant profile
        mockMvc.perform(put("/api/v1/tenants/current")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "businessNameAr", "شركة الفتح للتجارة",
                                "businessNameEn", "Al-Fath Trading",
                                "commercialRegistrationNo", "123456",
                                "taxRegistrationNo", "100200300"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.businessNameAr").value("شركة الفتح للتجارة"));

        // 2. Owner creates Branch B
        MvcResult brBRes = mockMvc.perform(post("/api/v1/branches")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "code", "BR-02",
                                "nameAr", "فرع المعادي",
                                "city", "القاهرة",
                                "mainBranch", false
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.code").value("BR-02"))
                .andReturn();
        String branchBId = objectMapper.readTree(brBRes.getResponse().getContentAsString())
                .get("data").get("id").asText();

        // Cannot deactivate main branch
        mockMvc.perform(patch("/api/v1/branches/" + mainBranchId + "/status")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("active", false))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("CANNOT_DEACTIVATE_MAIN_BRANCH"));

        // 3. Assigning unauthorized defaultBranchId rejected
        String cashierEmail = "cashier_" + UUID.randomUUID().toString().substring(0, 6) + "@example.com";
        mockMvc.perform(post("/api/v1/memberships")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", cashierEmail,
                                "fullName", "كاشير أول",
                                "initialPassword", "Cashier!123",
                                "role", "ROLE_CASHIER",
                                "defaultBranchId", branchBId,
                                "branchIds", List.of(mainBranchId)
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED_DEFAULT_BRANCH"));

        // 4. Add Cashier assigned ONLY to Main Branch
        MvcResult memRes = mockMvc.perform(post("/api/v1/memberships")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", cashierEmail,
                                "fullName", "كاشير أول",
                                "initialPassword", "Cashier!123",
                                "role", "ROLE_CASHIER",
                                "defaultBranchId", mainBranchId,
                                "branchIds", List.of(mainBranchId)
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.role").value("ROLE_CASHIER"))
                .andReturn();
        String cashierMembershipId = objectMapper.readTree(memRes.getResponse().getContentAsString())
                .get("data").get("id").asText();

        // 5. Cashier logs in & validates branch access isolation
        MvcResult cashierLogin = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", cashierEmail,
                                "password", "Cashier!123"
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        String cashierToken = objectMapper.readTree(cashierLogin.getResponse().getContentAsString())
                .get("data").get("accessToken").asText();

        // Cashier sees only Main Branch in listing
        mockMvc.perform(get("/api/v1/branches")
                        .header("Authorization", "Bearer " + cashierToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(mainBranchId));

        // Cashier accessing Branch B (same tenant!) rejected with 403 BRANCH_ACCESS_DENIED
        mockMvc.perform(get("/api/v1/branches/" + branchBId)
                        .header("Authorization", "Bearer " + cashierToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("BRANCH_ACCESS_DENIED"));

        // Cashier cannot create branches or memberships
        mockMvc.perform(post("/api/v1/branches")
                        .header("Authorization", "Bearer " + cashierToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "code", "ROGUE",
                                "nameAr", "فرع",
                                "mainBranch", false
                        ))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("INSUFFICIENT_PERMISSIONS"));

        // 6. Cross-tenant isolation: Owner B cannot access Tenant A's branch (RLS hides row -> 404)
        String ownerBEmail = "ownerB_" + UUID.randomUUID().toString().substring(0, 6) + "@example.com";
        String ownerBToken = createTenant(
                registerAndGetSelectionToken(ownerBEmail, "Pass!1234", "المالك ب"),
                "منشأة ب").get("accessToken").asText();

        mockMvc.perform(get("/api/v1/branches/" + mainBranchId)
                        .header("Authorization", "Bearer " + ownerBToken))
                .andExpect(status().isNotFound());

        // 7. Last owner protection
        String ownerMembershipId = tenantAData.get("activeTenant").get("membershipId").asText();
        mockMvc.perform(patch("/api/v1/memberships/" + ownerMembershipId + "/status")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("active", false))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("LAST_OWNER_REQUIRED"));

        // 8. Owner deactivates Cashier -> existing Cashier token immediately rejected
        mockMvc.perform(patch("/api/v1/memberships/" + cashierMembershipId + "/status")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("active", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.active").value(false));

        mockMvc.perform(get("/api/v1/branches")
                        .header("Authorization", "Bearer " + cashierToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("MEMBERSHIP_INACTIVE"));

        // 9. Profile update & password change
        mockMvc.perform(put("/api/v1/auth/profile")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("fullName", "المالك المعدل"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fullName").value("المالك المعدل"));

        mockMvc.perform(post("/api/v1/auth/change-password")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "currentPassword", "Pass!1234",
                                "newPassword", "NewPass!5678"
                        ))))
                .andExpect(status().isOk());
    }

    private String registerAndGetSelectionToken(String email, String password, String fullName) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email,
                                "password", password,
                                "fullName", fullName
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString())
                .get("data").get("selectionToken").asText();
    }

    private JsonNode createTenant(String token, String nameAr) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/tenants")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("businessNameAr", nameAr))))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("data");
    }
}
