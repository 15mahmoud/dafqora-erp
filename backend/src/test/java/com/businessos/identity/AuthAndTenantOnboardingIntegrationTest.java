package com.businessos.identity;

import com.businessos.support.AbstractIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AuthAndTenantOnboardingIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @DisplayName("Full registration -> onboarding -> multi-tenant selection -> refresh rotation -> suspension block")
    void fullAuthLifecycleAndSecurityChecks() throws Exception {
        String email = "Ahmad.Owner." + UUID.randomUUID().toString().substring(0, 6) + "@Example.COM";
        String phone = "+20 100-" + (1000000 + (int) (Math.random() * 8000000));

        // 1. Register user
        MvcResult regResult = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", "  " + email + "  ",
                                "phone", phone,
                                "password", "StrongPass!2026",
                                "fullName", "أحمد محمد"
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.requiresTenantSelection").value(true))
                .andExpect(jsonPath("$.data.selectionToken").isNotEmpty())
                .andReturn();

        JsonNode regData = objectMapper.readTree(regResult.getResponse().getContentAsString()).get("data");
        String selectionToken = regData.get("selectionToken").asText();

        // 2. Duplicate registration with different email casing rejected (409)
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email.toLowerCase(),
                                "password", "StrongPass!2026",
                                "fullName", "Duplicate"
                        ))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("DUPLICATE_ACCOUNT"));

        // 3. Selection token cannot access tenant-scoped business APIs (403)
        mockMvc.perform(get("/api/v1/tenants/current")
                        .header("Authorization", "Bearer " + selectionToken))
                .andExpect(status().isForbidden());

        // 4. Create first tenant using selectionToken
        MvcResult tenant1Result = mockMvc.perform(post("/api/v1/tenants")
                        .header("Authorization", "Bearer " + selectionToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "businessNameAr", "سوبر ماركت النور",
                                "businessNameEn", "Al-Nour Market"
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.requiresTenantSelection").value(false))
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.data.refreshToken").isNotEmpty())
                .andExpect(jsonPath("$.data.activeTenant.role").value("ROLE_OWNER"))
                .andExpect(jsonPath("$.data.accessibleBranches[0].mainBranch").value(true))
                .andReturn();

        JsonNode t1Data = objectMapper.readTree(tenant1Result.getResponse().getContentAsString()).get("data");
        String t1Id = t1Data.get("activeTenant").get("tenantId").asText();
        String accessToken1 = t1Data.get("accessToken").asText();
        String refreshToken1 = t1Data.get("refreshToken").asText();

        // 5. Create second tenant (user now owns 2 tenants)
        MvcResult tenant2Result = mockMvc.perform(post("/api/v1/tenants")
                        .header("Authorization", "Bearer " + accessToken1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "businessNameAr", "مخزن الأمل",
                                "businessNameEn", "Al-Amal Wholesale"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String t2Id = objectMapper.readTree(tenant2Result.getResponse().getContentAsString())
                .get("data").get("activeTenant").get("tenantId").asText();

        // 6. Wrong password & unknown user both return generic 401
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", email.toLowerCase(),
                                "password", "WrongPassword123"
                        ))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", "unknown_" + UUID.randomUUID() + "@example.com",
                                "password", "WrongPassword123"
                        ))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));

        // 7. Login with 2 active tenants returns short-lived selection token + 2 tenants
        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", email.toLowerCase(),
                                "password", "StrongPass!2026"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.requiresTenantSelection").value(true))
                .andExpect(jsonPath("$.data.tenants.length()").value(2))
                .andReturn();
        String multiSelectToken = objectMapper.readTree(loginResult.getResponse().getContentAsString())
                .get("data").get("selectionToken").asText();

        // 8. Select unauthorized tenant rejected (403)
        mockMvc.perform(post("/api/v1/auth/select-tenant")
                        .header("Authorization", "Bearer " + multiSelectToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("tenantId", UUID.randomUUID().toString()))))
                .andExpect(status().isForbidden());

        // 9. Select Tenant 1 succeeds
        mockMvc.perform(post("/api/v1/auth/select-tenant")
                        .header("Authorization", "Bearer " + multiSelectToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("tenantId", t1Id))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeTenant.tenantId").value(t1Id));

        // 10. Refresh token rotation & reuse detection
        MvcResult refreshResult = mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", refreshToken1))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.data.refreshToken").isNotEmpty())
                .andReturn();
        String refreshToken2 = objectMapper.readTree(refreshResult.getResponse().getContentAsString())
                .get("data").get("refreshToken").asText();
        assertThat(refreshToken2).isNotEqualTo(refreshToken1);

        // Reuse old refreshToken1 -> rejected AND revokes refreshToken2
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", refreshToken1))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("REFRESH_TOKEN_REUSED"));

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", refreshToken2))))
                .andExpect(status().isUnauthorized());

        // 11. Tenant suspension immediately blocks ALREADY-issued valid accessToken1 on Tenant 1!
        adminExecSql("UPDATE tenants SET status = 'SUSPENDED' WHERE id = '" + t1Id + "'");
        mockMvc.perform(get("/api/v1/tenants/current")
                        .header("Authorization", "Bearer " + accessToken1))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("TENANT_SUSPENDED"));

        // But Tenant 2 remains operational!
        mockMvc.perform(post("/api/v1/auth/select-tenant")
                        .header("Authorization", "Bearer " + multiSelectToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("tenantId", t2Id))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeTenant.tenantId").value(t2Id));
    }

    @Test
    @DisplayName("OpenAPI v3 spec and public health endpoints respond cleanly")
    void publicEndpointsAndOpenApi() throws Exception {
        mockMvc.perform(get("/api/v1/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.status").value("UP"));

        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openapi").exists());
    }

    @Test
    @DisplayName("Rate limiting blocks excessive login attempts with HTTP 429")
    void rateLimitingEnforcedOnLogin() throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "identifier", "ratelimit_" + UUID.randomUUID() + "@example.com",
                "password", "BadPass123"
        ));
        for (int i = 0; i < 20; i++) {
            mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isUnauthorized());
        }
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value("RATE_LIMIT_EXCEEDED"));
    }
}
