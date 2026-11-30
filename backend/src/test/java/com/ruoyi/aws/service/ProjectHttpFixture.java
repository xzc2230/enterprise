package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.auth.security.JwtService;
import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.testsupport.MySqlRedisTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
public abstract class ProjectHttpFixture extends MySqlRedisTestSupport {
    protected static final String ROUTE = "/api/aws/projects";
    @Autowired protected MockMvc mvc;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected ObjectMapper json;
    @Autowired protected JwtService jwt;
    @MockBean protected AwsStorageConfigService verifier;
    protected String merchant;
    protected String token;
    protected long user;
    protected long config;

    @BeforeEach
    protected void setupProjectFixture() {
        merchant = UUID.randomUUID().toString().replace("-", "");
        jdbc.update("INSERT INTO tb_version_merchant(merchant_no) VALUES (?)", merchant);
        jdbc.update("INSERT INTO sys_user(user_name,password) VALUES (?, 'unused')", merchant);
        user = jdbc.queryForObject("SELECT user_id FROM sys_user WHERE user_name=?", Long.class, merchant);
        jdbc.update("INSERT INTO sys_role(role_key,role_name) VALUES (?, 'project')", merchant);
        long role = jdbc.queryForObject("SELECT role_id FROM sys_role WHERE role_key=?", Long.class, merchant);
        jdbc.update("INSERT INTO sys_user_role VALUES (?,?)", user, role);
        jdbc.update("INSERT INTO sys_role_permission VALUES (?, '*:*:*')", role);
        jdbc.update("INSERT INTO sys_user_merchant_scope VALUES (?,?)", user, merchant);
        token = "Bearer " + jwt.issue(new LoginUser(user, merchant, Set.of()));
        config = newConfig();
        when(verifier.verifyForBinding(anyLong(), anyString())).thenAnswer(call ->
                jdbc.queryForObject("SELECT config_version FROM tb_aws_storage_config WHERE id=?", Long.class, (Long)call.getArgument(0)));
    }

    protected long newConfig() {
        String name = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO tb_aws_storage_config(name,region,bucket,access_key_ciphertext,secret_key_ciphertext,created_by,updated_by)
                VALUES (?, 'us-east-1', 'bucket', 'fixture', 'fixture', ?, ?)
                """, name, "user:" + user, "user:" + user);
        return jdbc.queryForObject("SELECT id FROM tb_aws_storage_config WHERE name=?", Long.class, name);
    }

    protected ResultActions createProject(String owner, String code) throws Exception {
        return mvc.perform(post(ROUTE).header("Authorization", token).contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("merchantNo",owner,"projectCode",code,"projectName","App",
                        "storageConfigId",config,"currency","USD"))));
    }

    protected JsonNode created() throws Exception {
        var result = createProject(merchant,"app").andExpect(status().isCreated()).andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray()).get("data");
    }

    protected ResultActions edit(long id, Map<String,?> fields) throws Exception {
        return mvc.perform(put(ROUTE + "/" + id).header("Authorization",token)
                .contentType("application/json").content(json.writeValueAsBytes(fields)));
    }

}
