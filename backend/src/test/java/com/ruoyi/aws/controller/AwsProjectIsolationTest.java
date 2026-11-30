package com.ruoyi.aws.controller;

import com.ruoyi.aws.service.ProjectHttpFixture;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

public class AwsProjectIsolationTest extends ProjectHttpFixture {
    @Test
    void serverScopesEveryRouteAndCountsOnlyVisibleRows() throws Exception {
        long id = created().get("id").asLong();
        jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=?",user);
        clearInvocations(verifier);
        mvc.perform(get(ROUTE).header("Authorization",token).param("merchantNo",merchant))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get(ROUTE + "/" + id).header("Authorization",token)).andExpect(status().isNotFound());
        edit(id,Map.of("projectName","foreign","status","DISABLED","storageConfigId",newConfig()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.requestId").isNotEmpty());
        mvc.perform(delete(ROUTE + "/" + id).header("Authorization",token)).andExpect(status().isNotFound());
        createProject(merchant,"new").andExpect(status().isNotFound());
        verifyNoInteractions(verifier);
        jdbc.update("INSERT INTO sys_user_project_scope VALUES (?,?)",user,id);
        mvc.perform(get(ROUTE).header("Authorization",token)).andExpect(jsonPath("$.data.total").value(1));
        mvc.perform(get(ROUTE + "/" + id).header("Authorization",token)).andExpect(status().isOk());
        jdbc.update("DELETE FROM sys_user_role WHERE user_id=?",user);
        mvc.perform(get(ROUTE + "/" + id).header("Authorization",token)).andExpect(status().isForbidden());
    }
}
