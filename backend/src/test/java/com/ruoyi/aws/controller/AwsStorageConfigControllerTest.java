package com.ruoyi.aws.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.auth.security.JwtService;
import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.storage.S3ClientFactory;
import org.springframework.boot.test.mock.mockito.MockBean;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.core.exception.SdkClientException;
import com.ruoyi.testsupport.MySqlRedisTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@AutoConfigureMockMvc(print=MockMvcPrint.NONE)
class AwsStorageConfigControllerTest extends MySqlRedisTestSupport {
    private static final String ROUTE = "/api/aws/storage-configs";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtService jwt;
    @Autowired ObjectMapper json;
    @MockBean S3ClientFactory clients;
    private String bearer;
    private long user;

    @BeforeEach
    void operator() {
        String username = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO sys_user(user_name,password) VALUES (?, 'unused')", username);
        user = jdbc.queryForObject("SELECT user_id FROM sys_user WHERE user_name=?", Long.class, username);
        jdbc.update("INSERT INTO sys_role(role_key,role_name) VALUES (?, 'storage')", username);
        long role = jdbc.queryForObject("SELECT role_id FROM sys_role WHERE role_key=?", Long.class, username);
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)", user, role);
        for (String action : List.of("add","list","edit","remove","test"))
            jdbc.update("INSERT INTO sys_role_permission(role_id,permission) VALUES (?,?)", role,"aws:storage:"+action);
        bearer = "Bearer " + jwt.issue(new LoginUser(user, username, Set.of()));
    }

    private Map<String,Object> request() {
        Map<String,Object> body = new HashMap<>();
        body.put("name", UUID.randomUUID().toString());
        body.put("bucket", "storage-example");
        body.put("region", "us-east-1");
        body.put("accessKey", UUID.randomUUID().toString());
        body.put("secretKey", UUID.randomUUID().toString());
        return body;
    }

    @Test
    void createReturnsRedactedDetailAndPersistsOnlyCiphertext() throws Exception {
        var request = request();
        var result = mvc.perform(post(ROUTE).header("Authorization", bearer).contentType("application/json")
                .content(json.writeValueAsBytes(request))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.credentialsConfigured").value(true))
                .andExpect(jsonPath("$.data.secretKey").doesNotExist()).andExpect(jsonPath("$.data.accessKey").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        long id = json.readTree(result).at("/data/id").asLong();
        for (String key : List.of("accessKey", "secretKey"))
            assertThat(result.contains((String)request.get(key))).isFalse();
        String stored = jdbc.queryForObject("SELECT secret_key_ciphertext FROM tb_aws_storage_config WHERE id=?", String.class, id);
        assertThat(stored.equals(request.get("secretKey"))).isFalse();
        mvc.perform(get(ROUTE+"/"+id).header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.credentialsConfigured").value(true));
    }

    private long create(Map<String,Object> request) throws Exception {
        return json.readTree(mvc.perform(post(ROUTE).header("Authorization", bearer).contentType("application/json")
                .content(json.writeValueAsBytes(request))).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsByteArray()).at("/data/id").asLong();
    }

    private org.springframework.test.web.servlet.ResultActions update(long id, Map<String,Object> body) throws Exception {
        return mvc.perform(put(ROUTE+"/"+id).header("Authorization", bearer).contentType("application/json")
                .content(json.writeValueAsBytes(body)));
    }

    private String stored(long id) {
        return jdbc.queryForObject("SELECT secret_key_ciphertext FROM tb_aws_storage_config WHERE id=?", String.class,id);
    }

    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void editPreservesOptionalValuesAndRequiresVerifiedPairedRotation(org.springframework.boot.test.system.CapturedOutput output) throws Exception {
        var request = request();
        request.put("endpoint", "https://example.test/");
        request.put("pathStyleAccess",true);
        long id = create(request);
        String original = stored(id);
        request.keySet().removeAll(List.of("endpoint","pathStyleAccess","secretKey","accessKey"));
        request.put("status","ENABLED");
        update(id,request).andExpect(status().isOk()).andExpect(jsonPath("$.data.pathStyleAccess").value(true))
                .andExpect(jsonPath("$.data.endpoint").value("https://example.test"));
        assertThat(original.equals(stored(id))).isTrue();
        request.put("accessKey", UUID.randomUUID().toString());
        update(id,request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"));
        request.put("secretKey", UUID.randomUUID().toString());
        when(clients.accountId(any())).thenReturn("123456789012","987654321098");
        update(id,request).andExpect(status().isConflict());
        assertThat(original.equals(stored(id))).isTrue();
        when(clients.accountId(any())).thenReturn("123456789012");
        doThrow(S3Exception.builder().statusCode(403).build()).doNothing().when(clients).verifyReadWrite(any());
        update(id,request).andExpect(status().isConflict());
        assertThat(original.equals(stored(id))).isTrue();
        update(id,request).andExpect(status().isOk()).andExpect(jsonPath("$.data.accountId").value("123456789012"));
        verify(clients,times(2)).verifyReadWrite(any());
        assertThat(original.equals(stored(id))).isFalse();
        assertThat(output.getAll().contains((String)request.get("accessKey")) || output.getAll().contains((String)request.get("secretKey"))).isFalse();
        assertThat(output.getAll()).contains("changed=credentials");
    }

    @Test
    void scopedCrudAndRoutePermissions() throws Exception {
        var body = request();
        long first = create(body);
        // The approved database dictionary permits multiple configurations for the same target and name.
        long second = create(body);
        mvc.perform(get(ROUTE).param("pageSize","1").header("Authorization",bearer))
                .andExpect(jsonPath("$.data.total").value(2)).andExpect(jsonPath("$.data.items.length()").value(1));
        mvc.perform(get(ROUTE).param("pageSize","201").header("Authorization",bearer))
                .andExpect(status().isBadRequest());
        long owner = user;
        String ownerBearer = bearer;
        operator();
        mvc.perform(get(ROUTE+"/"+first).header("Authorization",bearer)).andExpect(status().isNotFound());
        mvc.perform(get(ROUTE).header("Authorization",bearer)).andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(delete(ROUTE+"/"+first).header("Authorization",bearer)).andExpect(status().isNotFound());
        mvc.perform(delete(ROUTE+"/"+second).header("Authorization",ownerBearer)).andExpect(status().isNoContent());
        jdbc.update("DELETE FROM sys_user_role WHERE user_id=?",owner);
        for (var call : List.of(get(ROUTE),post(ROUTE),get(ROUTE+"/"+first),put(ROUTE+"/"+first),
                delete(ROUTE+"/"+first),post(ROUTE+"/"+first+"/test"))) {
            mvc.perform(call.header("Authorization",ownerBearer).contentType("application/json").content("{}"))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
    }

    @Test
    void persistsSanitizedTestResultsAndClosesClients() throws Exception {
        long id = create(request());
        var s3 = mock(S3Client.class);
        when(clients.create(any())).thenReturn(s3);
        when(clients.accountId(any())).thenReturn("123456789012");
        var messages = List.of("OK","FORBIDDEN","NOT_FOUND","TIMEOUT","DNS_ERROR","NETWORK_ERROR","INVALID_CREDENTIALS","CONFIGURATION_ERROR");
        when(s3.headBucket(any(HeadBucketRequest.class)))
                .thenReturn(HeadBucketResponse.builder().build())
                .thenThrow(S3Exception.builder().statusCode(403).build())
                .thenThrow(S3Exception.builder().statusCode(404).build())
                .thenThrow(SdkClientException.create("sensitive details",new java.net.SocketTimeoutException()))
                .thenThrow(SdkClientException.create("sensitive details",new java.net.UnknownHostException()))
                .thenThrow(SdkClientException.create("sensitive details",new java.net.ConnectException()))
                .thenThrow(S3Exception.builder().statusCode(403).awsErrorDetails(software.amazon.awssdk.awscore.exception.AwsErrorDetails
                        .builder().errorCode("InvalidAccessKeyId").build()).build())
                .thenThrow(S3Exception.builder().statusCode(400).build());
        for (String message : messages) {
            mvc.perform(post(ROUTE+"/"+id+"/test").header("Authorization",bearer))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.success").value(message.equals("OK")))
                    .andExpect(jsonPath("$.data.message").value(message)).andExpect(jsonPath("$.data.testedAt").exists());
            assertThat(jdbc.queryForObject("SELECT last_test_result FROM tb_aws_storage_config WHERE id=?",String.class,id))
                    .isEqualTo(message);
        }
        verify(s3,times(messages.size())).close();
    }

    @Test
    void rejectsBoundDisableDeleteRoutingAndKmsChanges() throws Exception {
        var body = request();
        long id = create(body);
        String merchant = scopedMerchant();
        jdbc.update("UPDATE tb_aws_storage_config SET first_bound_at=NOW() WHERE id=?",id);
        jdbc.update("""
            INSERT INTO tb_storage_project(merchant_no,project_code,project_name,storage_config_id,root_prefix,currency,status,created_by,updated_by)
            VALUES (?, 'A','A',?,'a/','USD','DISABLED','actor','actor')
            """,merchant,id);
        body.keySet().removeAll(List.of("accessKey","secretKey"));
        body.put("status","DISABLED");
        update(id,body).andExpect(status().isConflict());
        body.put("status","ENABLED");
        body.put("kmsKeyId","replacement");
        update(id,body).andExpect(status().isConflict());
        body.remove("kmsKeyId");
        body.put("bucket","other-example");
        update(id,body).andExpect(status().isConflict());
        mvc.perform(delete(ROUTE+"/"+id).header("Authorization",bearer)).andExpect(status().isConflict());
        // Earlier mapper users could persist equivalent endpoint spellings before normalization.
        jdbc.update("UPDATE tb_aws_storage_config SET endpoint='https://EXAMPLE.test:443/' WHERE id=?",id);
        body.put("bucket","storage-example");
        body.put("endpoint","https://example.test");
        body.put("name","Renamed");
        update(id,body).andExpect(status().isOk()).andExpect(jsonPath("$.data.name").value("Renamed"));
        assertThat(jdbc.queryForObject("SELECT endpoint FROM tb_aws_storage_config WHERE id=?",String.class,id))
                .isEqualTo("https://EXAMPLE.test:443/");
    }

    @Test
    void rejectsMalformedInputAndDoesNotEchoIt() throws Exception {
        var body = request();
        for (var invalid : List.of(Map.entry("status", (Object)0), Map.entry("bucket",(Object)"bad/bucket"),
                Map.entry("region",(Object)"bad region"), Map.entry("accessKey",(Object)123),
                Map.entry("pathStyleAccess",(Object)"perhaps"), Map.entry("endpoint",(Object)"https://user:password@example.test"))) {
            var bad = new HashMap<>(body);
            bad.put(invalid.getKey(),invalid.getValue());
            var content = mvc.perform(post(ROUTE).header("Authorization",bearer).contentType("application/json")
                    .content(json.writeValueAsBytes(bad))).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_ARGUMENT")).andExpect(jsonPath("$.requestId").isNotEmpty())
                    .andReturn().getResponse().getContentAsString();
            assertThat(content.contains((String)body.get("secretKey"))).isFalse();
        }
    }

    @Test
    void nonterminalMigrationPinsUnboundDestinationButAllowsConnectionTest() throws Exception {
        var body = request();
        long target = create(body);
        long source = create(request());
        String merchant = scopedMerchant();
        jdbc.update("""
            INSERT INTO tb_storage_project(merchant_no,project_code,project_name,storage_config_id,root_prefix,currency,created_by,updated_by)
            VALUES (?, 'A','A',?,'a/','USD','actor','actor')
            """,merchant,source);
        long project = jdbc.queryForObject("SELECT id FROM tb_storage_project WHERE merchant_no=?",Long.class,merchant);
        jdbc.update("""
            INSERT INTO tb_file_operation_task(merchant_no,project_id,task_type,operation,subject_id,key_hash,payload_hash,payload,status,created_by,updated_by)
            VALUES (?,?,'STORAGE_MIGRATE','STORAGE_MIGRATE','user:1',REPEAT('a',64),REPEAT('b',64),
                JSON_OBJECT('sourceConfigId',?,'targetConfigId',?),'ALERT','actor','actor')
            """,merchant,project,source,target);
        body.keySet().removeAll(List.of("accessKey","secretKey"));
        body.put("status","DISABLED");
        update(target,body).andExpect(status().isConflict());
        mvc.perform(delete(ROUTE+"/"+target).header("Authorization",bearer)).andExpect(status().isConflict());
        var s3 = mock(S3Client.class);
        when(clients.create(any())).thenReturn(s3);
        when(clients.accountId(any())).thenReturn("123456789012");
        mvc.perform(post(ROUTE+"/"+target+"/test").header("Authorization",bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.success").value(true));
        assertThat(jdbc.queryForObject("SELECT config_version FROM tb_aws_storage_config WHERE id=?",Long.class,target)).isZero();
        jdbc.update("UPDATE tb_file_operation_task SET result=JSON_OBJECT('retired',true) WHERE project_id=?",project);
        update(target,body).andExpect(status().isOk());
    }

    private String scopedMerchant() {
        String merchant = UUID.randomUUID().toString().replace("-","");
        jdbc.update("INSERT INTO tb_version_merchant(merchant_no) VALUES (?)",merchant);
        jdbc.update("INSERT INTO sys_user_merchant_scope VALUES (?,?)",user,merchant);
        return merchant;
    }

    @Test
    void sharedConfigWritesRequireEveryProjectToBeInScope() throws Exception {
        var body = request();
        long config = create(body);
        String first = scopedMerchant();
        String second = scopedMerchant();
        for (String merchant : List.of(first,second)) {
            jdbc.update("""
                INSERT INTO tb_storage_project(merchant_no,project_code,project_name,storage_config_id,root_prefix,currency,created_by,updated_by)
                VALUES (?, 'A','A',?,'a/','USD','actor','actor')
                """,merchant,config);
        }
        jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=? AND merchant_no=?",user,second);
        mvc.perform(get(ROUTE+"/"+config).header("Authorization",bearer)).andExpect(status().isOk());
        body.keySet().removeAll(List.of("accessKey","secretKey"));
        body.put("status","ENABLED");
        update(config,body).andExpect(status().isNotFound());
        mvc.perform(post(ROUTE+"/"+config+"/test").header("Authorization",bearer)).andExpect(status().isNotFound());
        verifyNoInteractions(clients);
        jdbc.update("INSERT INTO sys_user_project_scope SELECT ?,id FROM tb_storage_project WHERE merchant_no=?",user,second);
        update(config,body).andExpect(status().isOk());
    }

    @Test
    void rotationRechecksVersionAfterRemoteVerification() throws Exception {
        var body = request();
        long id = create(body);
        String original = stored(id);
        body.put("status","ENABLED");
        body.put("accessKey",UUID.randomUUID().toString());
        body.put("secretKey",UUID.randomUUID().toString());
        when(clients.accountId(any())).thenReturn("123456789012");
        doAnswer(call -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            jdbc.update("UPDATE tb_aws_storage_config SET config_version=config_version+1,name='Concurrent' WHERE id=?",id);
            return null;
        }).when(clients).verifyReadWrite(any());
        update(id,body).andExpect(status().isConflict());
        assertThat(original.equals(stored(id))).isTrue();
        mvc.perform(get(ROUTE+"/"+id).header("Authorization",bearer)).andExpect(jsonPath("$.data.name").value("Concurrent"));
    }
}
