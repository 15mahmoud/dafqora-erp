package com.businessos.exporting;

import com.businessos.support.AbstractIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class OperationsExportTest extends AbstractIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Test
    void ownerExportIsBoundedToTenant_AndPreservesDecimalValues() throws Exception {
        var a=setup(); var b=setup();
        data(send("/api/v1/products",a.token, Map.of("sku","A-EXPORT", "nameAr","صنف", "unitOfMeasure","PIECE",
                "sellingPrice","25.3456", "defaultCostPrice","20.0000")),201);
        data(send("/api/v1/products",b.token, Map.of("sku","B-EXPORT", "nameAr","صنف", "unitOfMeasure","PIECE",
                "sellingPrice","1.00", "defaultCostPrice","1.00")),201);
        var from=LocalDate.now(ZoneId.of("Africa/Cairo")).minusDays(1);
        var path="/api/v1/exports/operations";
        mvc.perform(get(path).param("branchId",a.branch).param("from",from.toString()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(path).param("branchId",b.branch).param("from",from.toString()).header("Authorization","Bearer "+a.token))
                .andExpect(status().isNotFound());
        mvc.perform(get(path).param("branchId",a.branch).param("from",from.plusDays(4).toString()).header("Authorization","Bearer "+a.token))
                .andExpect(status().isBadRequest());
        var result=data(mvc.perform(get(path).param("branchId",a.branch).param("from",from.toString()).header("Authorization","Bearer "+a.token))
                .andExpect(header().string("Cache-Control","no-store")),200);
        var sets=result.path("datasets");
        assertThat(sets.path("catalog").size()).isEqualTo(1);
        assertThat(sets.path("catalog").get(0).path("sku").asText()).isEqualTo("A-EXPORT");
        assertThat(sets.path("catalog").get(0).path("selling_price").textValue()).isEqualTo("25.3456");
        assertThat(sets.path("stockBalances").isArray()).isTrue();
        assertThat(sets.has("users")).isFalse();
        assertThat(result.toString()).doesNotContain("password", "B-EXPORT", "refresh_tokens");
    }

    @Test
    void customerStatementTracksOpeningDebtAndEnforcesTenantAndBranch() throws Exception {
        var a=setup(); var b=setup();
        var customer=data(send("/api/v1/sales/customers",a.token,Map.of("nameAr","عميل حساب")),201).path("id").asText();
        var fixture=Map.of("branchId",a.branch,"receivables",List.of(Map.of("partyId",customer,"amount",100,"reference","OLD-1","dueDate","2026-02-05")));
        data(mvc.perform(post("/api/v1/opening-balances/apply").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(fixture))
                .header("Authorization","Bearer "+a.token).header("X-Idempotency-Key",UUID.randomUUID().toString())),201);
        var path="/api/v1/exports/customer-statement";
        mvc.perform(get(path).param("branchId",b.branch).param("customerId",customer).header("Authorization","Bearer "+b.token))
                .andExpect(status().isNotFound());
        var report=data(mvc.perform(get(path).param("branchId",a.branch).param("customerId",customer).header("Authorization","Bearer "+a.token)),200);
        assertThat(report.path("amountDue").asText()).isEqualTo("100.0000");
        assertThat(report.path("documents").get(0).path("reference").asText()).isEqualTo("OLD-1");
        assertThat(report.path("documents").get(0).path("due_date").asText()).contains("2026-02-05");
    }
    record Workspace(String token,String branch){}
    private Workspace setup() throws Exception {
        var user=data(send("/api/v1/auth/register",null,Map.of("email",UUID.randomUUID()+"@example.test","password","Pass!1234","fullName","Owner Test")),201);
        var org=data(send("/api/v1/tenants",user.path("selectionToken").asText(),Map.of("businessNameAr","تصدير "+UUID.randomUUID())),201);
        return new Workspace(org.path("accessToken").asText(),org.path("accessibleBranches").get(0).path("id").asText());
    }
    private ResultActions send(String path,String token,Object value) throws Exception{
        var req=post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(value));
        if(token!=null)req.header("Authorization","Bearer "+token);
        return mvc.perform(req);
    }
    private JsonNode data(ResultActions result,int code) throws Exception{
        return json.readTree(result.andExpect(status().is(code)).andReturn().getResponse().getContentAsString()).path("data");
    }
}
