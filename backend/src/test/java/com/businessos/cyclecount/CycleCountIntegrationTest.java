package com.businessos.cyclecount;

import com.businessos.support.AbstractIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CycleCountIntegrationTest extends AbstractIntegrationTest {
    private static final String ROOT="/api/v1";
    private static final String INV=ROOT+"/inventory";
    private static final String COUNTS=INV+"/cycle-counts";
    private static final String PASSWORD="CycleTest!123";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void clerkSubmitsOnlyWithinBranchAndConcurrentApprovalPostsOneLedgerMovement()throws Exception{
        var owner=owner();var outsider=owner();var clerk=clerk(owner);
        var anotherBranch=send(ROOT+"/branches",owner.token,Map.of("code","EXTRA","nameAr","فرع ثان","mainBranch",false),201,null).path("id").asText();
        String p=product(owner,"CYCLE-1"), foreign=product(outsider,"FOREIGN");
        receive(owner,p,10);
        var payload=Map.of("branchId",owner.branch,"productIds",List.of(p));
        send(COUNTS,owner.token,payload,400,null);
        send(COUNTS,clerk,Map.of("branchId",anotherBranch,"productIds",List.of(p)),403,"outside-branch");
        send(COUNTS,owner.token,Map.of("branchId",owner.branch,"productIds",List.of(foreign)),404,"outside-tenant");
        JsonNode count=send(COUNTS,clerk,payload,200,"draft-1");
        String id=count.path("id").asText();
        assertThat(count.path("status").asText()).isEqualTo("DRAFT");
        assertThat(count.path("lines").get(0).path("expectedQuantity").asInt()).isEqualTo(10);
        assertThat(send(COUNTS,clerk,payload,200,"draft-1").path("id").asText()).isEqualTo(id);
        mvc.perform(get(COUNTS+"/"+id).header("Authorization","Bearer "+outsider.token)).andExpect(status().isNotFound());
        var output=send(COUNTS+"/"+id+"/submit",clerk,Map.of("lines",List.of(Map.of("productId",p,"actualQuantity",8))),400,null);
        assertThat(output.path("code").asText()).isEqualTo("STOCK_COUNT_REASON_REQUIRED");
        var actual=Map.of("lines",List.of(Map.of("productId",p,"actualQuantity",8,"reason","Found fewer")));
        send(COUNTS+"/"+id+"/submit",clerk,actual,200,null);
        send(COUNTS+"/"+id+"/submit",clerk,actual,200,null);
        assertThat(balance(owner,p)).isEqualTo(10);
        send(COUNTS+"/"+id+"/approve",clerk,null,403,null);
        try(var threads=Executors.newFixedThreadPool(2)){
            var calls=threads.invokeAll(List.<Callable<JsonNode>>of(
                ()->send(COUNTS+"/"+id+"/approve",owner.token,null,200,null),
                ()->send(COUNTS+"/"+id+"/approve",owner.token,null,200,null)));
            var first=calls.get(0).get();var second=calls.get(1).get();
            assertThat(first.path("status").asText()).isEqualTo("APPROVED");
            var movement=first.path("lines").get(0).path("movementId");
            assertThat(movement.isTextual()).isTrue();
            assertThat(second.path("lines").get(0).path("movementId")).isEqualTo(movement);
        }
        assertThat(balance(owner,p)).isEqualTo(8);
        var json=body(mvc.perform(get(INV+"/movements").param("branchId",owner.branch).param("productId",p)
            .header("Authorization","Bearer "+owner.token)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(json.path("data").path("totalElements").asInt()).isEqualTo(2);
    }

    @Test
    void netZeroInterveningChangesInvalidateEntireCountAndRejectedCountCannotApply()throws Exception{
        var owner=owner();
        String a=product(owner,"A"),b=product(owner,"B");
        receive(owner,a,3);receive(owner,b,5);
        var submitted=send(COUNTS,owner.token,Map.of("branchId",owner.branch,"productIds",List.of(a,b)),200,"draft-net-zero");
        String id=submitted.path("id").asText(), path=COUNTS+"/"+id;
        send(path+"/submit",owner.token,Map.of("lines",List.of(Map.of("productId",a,"actualQuantity",4,"reason","Recount A"),
            Map.of("productId",b,"actualQuantity",6,"reason","Recount B"))),200,null);
        receive(owner,b,1);
        send(INV+"/issue",owner.token,Map.of("branchId",owner.branch,"productId",b,"quantity",1,"spoilage",false),200,null);
        assertThat(balance(owner,b)).isEqualTo(5);
        assertThat(send(path+"/approve",owner.token,null,409,null).path("code").asText()).isEqualTo("STOCK_COUNT_STALE");
        assertThat(balance(owner,a)).isEqualTo(3);
        assertThat(balance(owner,b)).isEqualTo(5);
        assertThat(send(path+"/reject",owner.token,Map.of("reason","Fresh count needed"),200,null).path("status").asText()).isEqualTo("REJECTED");
        send(path+"/approve",owner.token,null,409,null);
    }

    private Owner owner()throws Exception{
        var account=send(ROOT+"/auth/register",null,Map.of("email","cycle-"+UUID.randomUUID()+"@example.test","password",PASSWORD,"fullName","Cycle Owner"),201,null);
        var tenant=send(ROOT+"/tenants",account.path("selectionToken").asText(),Map.of("businessNameAr","جرد يومي"),201,null);
        return new Owner(tenant.path("accessToken").asText(),tenant.path("accessibleBranches").get(0).path("id").asText());
    }
    private String clerk(Owner owner)throws Exception{
        String email="cycle-clerk-"+UUID.randomUUID()+"@example.test";
        send(ROOT+"/memberships",owner.token,Map.of("email",email,"initialPassword",PASSWORD,"fullName","Cycle Clerk",
            "role","ROLE_INVENTORY_CLERK","branchIds",List.of(owner.branch),"defaultBranchId",owner.branch),201,null);
        return send(ROOT+"/auth/login",null,Map.of("identifier",email,"password",PASSWORD),200,null).path("accessToken").asText();
    }
    private String product(Owner owner,String sku)throws Exception{
        return send(ROOT+"/products",owner.token,Map.of("sku",sku,"nameAr","منتج جرد "+sku,"unitOfMeasure","PIECE",
            "defaultCostPrice",10,"sellingPrice",20),201,null).path("id").asText();
    }
    private void receive(Owner owner,String product,int qty)throws Exception{
        send(INV+"/receipt",owner.token,Map.of("branchId",owner.branch,"productId",product,"quantity",qty,"unitCost",10),200,null);
    }
    private int balance(Owner owner,String product)throws Exception{
        var res=mvc.perform(get(INV+"/balances").param("branchId",owner.branch).header("Authorization","Bearer "+owner.token))
            .andExpect(status().isOk()).andReturn();
        for(var b:body(res.getResponse().getContentAsString()).path("data"))
            if(b.path("productId").asText().equals(product)) return b.path("quantityOnHand").asInt();
        return 0;
    }
    private JsonNode send(String path,String token,Map<String,?> data,int status,String key)throws Exception{
        var req=post(path);
        if(data!=null)req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(data));
        if(token!=null)req.header("Authorization","Bearer "+token);
        if(key!=null)req.header("X-Idempotency-Key",key);
        var res=mvc.perform(req).andReturn().getResponse();
        assertThat(res.getStatus()).withFailMessage("%s: %d, response %s",path,res.getStatus(),res.getContentAsString()).isEqualTo(status);
        return body(res.getContentAsString()).path(status<400?"data":"error");
    }
    private JsonNode body(String text)throws Exception{return json.readTree(text);}
    private record Owner(String token,String branch){}
}
