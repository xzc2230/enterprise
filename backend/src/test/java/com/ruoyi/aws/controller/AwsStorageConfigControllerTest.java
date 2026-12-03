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
@org.springframework.test.context.TestPropertySource(properties={"aws.storage.allowed-endpoints=https://localhost","aws.storage.allow-local-endpoints=true"})
class AwsStorageConfigControllerTest extends MySqlRedisTestSupport {
    private static final String ROUTE = "/api/aws/storage-configs";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtService jwt;
    @Autowired ObjectMapper json;
    @Autowired org.springframework.context.ApplicationContext application;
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

    @Test void identityEndpointUsesSavedCredentialsWithoutTouchingS3() throws Exception {
        long id=create(request());
        when(clients.callerIdentity(any(),any())).thenReturn(software.amazon.awssdk.services.sts.model.GetCallerIdentityResponse.builder()
                .account("123456789012").arn("arn:aws:iam::123456789012:user/app").build());
        mvc.perform(get(ROUTE+"/"+id+"/identity").header("Authorization",bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(true)).andExpect(jsonPath("$.data.accountId").value("123456789012"))
                .andExpect(jsonPath("$.data.principalArn").value("arn:aws:iam::123456789012:user/app"))
                .andExpect(jsonPath("$.data.accessKey").doesNotExist()).andExpect(jsonPath("$.data.secretKey").doesNotExist());
        verify(clients,never()).create(any());
        jdbc.update("DELETE rp FROM sys_role_permission rp JOIN sys_user_role ur ON ur.role_id=rp.role_id WHERE ur.user_id=? AND rp.permission='aws:storage:test'",user);
        mvc.perform(get(ROUTE+"/"+id+"/identity").header("Authorization",bearer)).andExpect(status().isForbidden());
    }
    @Test void identityEndpointSanitizesAwsFailures() throws Exception {
        long id=create(request());
        when(clients.callerIdentity(any(),any())).thenThrow(SdkClientException.create("sensitive-details",new java.net.SocketTimeoutException()));
        String response=mvc.perform(get(ROUTE+"/"+id+"/identity").header("Authorization",bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(false)).andExpect(jsonPath("$.data.errorCode").value("TIMEOUT"))
                .andReturn().getResponse().getContentAsString();
        assertThat(response).doesNotContain("sensitive-details");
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
        request.put("endpoint", "https://localhost/");
        request.put("pathStyleAccess",true);
        long id = create(request);
        String original = stored(id);
        request.keySet().removeAll(List.of("endpoint","pathStyleAccess","secretKey","accessKey"));
        request.put("status","ENABLED");
        update(id,request).andExpect(status().isOk()).andExpect(jsonPath("$.data.pathStyleAccess").value(true))
                .andExpect(jsonPath("$.data.endpoint").value("https://localhost"));
        assertThat(original.equals(stored(id))).isTrue();
        request.put("accessKey", UUID.randomUUID().toString());
        update(id,request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"));
        request.put("secretKey", UUID.randomUUID().toString());
        var bucket = new ProbeBucketFixture();
        when(clients.create(any())).thenReturn(bucket.s3);
        when(clients.accountId(any(),any())).thenReturn("123456789012","987654321098");
        update(id,request).andExpect(status().isConflict());
        assertThat(original.equals(stored(id))).isTrue();
        verify(clients,times(2)).accountId(any(),any());
        assertThat(bucket.written).isEmpty();
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        bucket.denyList = true;
        update(id,request).andExpect(status().isConflict());
        assertThat(original.equals(stored(id))).isTrue();
        bucket.denyList = false;
        var rotation = finishRotation(id,request).andExpect(status().isOk()).andExpect(jsonPath("$.data.accountId").value("123456789012")).andReturn();
        assertThat(bucket.written).hasSize(1);
        assertThat(original.equals(stored(id))).isFalse();
        assertThat(output.getAll().contains((String)request.get("accessKey")) || output.getAll().contains((String)request.get("secretKey"))).isFalse();
        assertThat(output.getAll()).contains("changed=credentials");
        String requestId = (String) rotation.getRequest().getAttribute("requestId");
        assertThat(output.getAll().lines().anyMatch(line -> line.contains("requestId="+requestId)
                && line.contains("action=ROTATE") && line.contains("result=OK"))).isTrue();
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
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        when(s3.listObjectVersions(any(ListObjectVersionsRequest.class))).thenReturn(ListObjectVersionsResponse.builder().build());
        var messages = List.of("REACHABLE_READ_ONLY","FORBIDDEN","NOT_FOUND","TIMEOUT","TIMEOUT","TIMEOUT","DNS_ERROR","NETWORK_ERROR","INVALID_CREDENTIALS","CONFIGURATION_ERROR");
        when(s3.headBucket(any(HeadBucketRequest.class)))
                .thenReturn(HeadBucketResponse.builder().build())
                .thenThrow(S3Exception.builder().statusCode(403).build())
                .thenThrow(S3Exception.builder().statusCode(404).build())
                .thenThrow(SdkClientException.create("sensitive details",new java.net.SocketTimeoutException()))
                .thenThrow(SdkClientException.create("sensitive details",new org.apache.http.conn.ConnectTimeoutException()))
                .thenThrow(SdkClientException.create("sensitive details",new java.io.InterruptedIOException()))
                .thenThrow(SdkClientException.create("sensitive details",new java.net.UnknownHostException()))
                .thenThrow(SdkClientException.create("sensitive details",new java.net.ConnectException()))
                .thenThrow(S3Exception.builder().statusCode(403).awsErrorDetails(software.amazon.awssdk.awscore.exception.AwsErrorDetails
                        .builder().errorCode("InvalidAccessKeyId").build()).build())
                .thenThrow(S3Exception.builder().statusCode(400).build());
        for (String message : messages) {
            var result = mvc.perform(post(ROUTE+"/"+id+"/test").header("Authorization",bearer));
            if (List.of("TIMEOUT", "DNS_ERROR", "NETWORK_ERROR").contains(message)) {
                result.andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("DEPENDENCY_UNAVAILABLE"))
                        .andExpect(jsonPath("$.message").value("Storage service unavailable"))
                        .andExpect(jsonPath("$.requestId").isNotEmpty());
                assertThat(result.andReturn().getResponse().getContentAsString()).doesNotContain("sensitive details");
            } else {
                result.andExpect(status().isOk()).andExpect(jsonPath("$.data.success").value(message.equals("REACHABLE_READ_ONLY")))
                        .andExpect(jsonPath("$.data.message").value(message)).andExpect(jsonPath("$.data.testedAt").exists());
            }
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
        jdbc.update("UPDATE tb_aws_storage_config SET endpoint='https://LOCALHOST:443/' WHERE id=?",id);
        body.put("bucket","storage-example");
        body.put("endpoint","https://localhost");
        body.put("name","Renamed");
        update(id,body).andExpect(status().isOk()).andExpect(jsonPath("$.data.name").value("Renamed"));
        assertThat(jdbc.queryForObject("SELECT endpoint FROM tb_aws_storage_config WHERE id=?",String.class,id))
                .isEqualTo("https://LOCALHOST:443/");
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
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        when(s3.listObjectVersions(any(ListObjectVersionsRequest.class))).thenReturn(ListObjectVersionsResponse.builder().build());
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

    private record HistoricalCleanup(long source,long file,String read,String original,String tenantA,
            Map<String,Object> body,ProbeBucketFixture bucket,com.ruoyi.aws.mapper.AwsStorageConfigMapper mapper) {}

    private HistoricalCleanup migratedCleanup(boolean bound) throws Exception {
        var body=request();
        long source=create(body), destination=create(request());
        jdbc.update("UPDATE tb_aws_storage_config SET verified_account_id='123456789012' WHERE id=?",source);
        var mapper=application.getBean(com.ruoyi.aws.mapper.AwsStorageConfigMapper.class);
        mapper.captureCleanupRoute(source);
        long generation=mapper.capturedGeneration(source);
        String original=stored(source);
        String tenantA=scopedMerchant();
        jdbc.update("INSERT INTO tb_storage_project(merchant_no,project_code,project_name,storage_config_id,root_prefix,currency,created_by,updated_by) VALUES (?,'A','A',?,'tenant/a','USD','actor','actor')",tenantA,source);
        long project=jdbc.queryForObject("SELECT id FROM tb_storage_project WHERE merchant_no=?",Long.class,tenantA);
        jdbc.update("INSERT INTO tb_file_folder(project_id,folder_name,path_cache,depth,status,created_by,updated_by) VALUES (?,'/','/',0,'ACTIVE','actor','actor')",project);
        long folder=jdbc.queryForObject("SELECT id FROM tb_file_folder WHERE project_id=?",Long.class,project);
        String physical="tenant/a/objects/2026/01/object", read="tenant/a/.file-center/published/old/copy";
        jdbc.update("INSERT INTO tb_file_object(project_id,folder_id,storage_config_id,display_name,object_key,origin,size_bytes,sha256,status,created_by,updated_by) VALUES (?,?,?,'A',?,'S3',1,REPEAT('a',64),'AVAILABLE','actor','actor')",project,folder,source,physical);
        long file=jdbc.queryForObject("SELECT id FROM tb_file_object WHERE project_id=?",Long.class,project);
        jdbc.update("""
                INSERT INTO tb_file_publication_location(file_id,storage_config_id,operation_hash,physical_key,physical_etag,read_key,read_version,
                    read_etag,purpose,status,cleanup_scope,cleanup_route_generation,cleanup_route_digest)
                SELECT ?,?,REPEAT('a',64),?,'etag',?,'version','etag','UPLOAD','READY','FILE_CONTENT',route_generation,route_digest
                FROM tb_file_cleanup_route WHERE storage_config_id=? AND route_generation=?
                """,file,source,physical,read,source,generation);
        jdbc.update("UPDATE tb_storage_project SET storage_config_id=? WHERE id=?",destination,project);
        jdbc.update("UPDATE tb_file_object SET storage_config_id=? WHERE id=?",destination,file);
        if (bound)
            jdbc.update("INSERT INTO tb_storage_project(merchant_no,project_code,project_name,storage_config_id,root_prefix,currency,created_by,updated_by) VALUES (?,'B','B',?,'tenant/b','USD','actor','actor')",scopedMerchant(),source);
        var bucket=new ProbeBucketFixture();
        when(clients.create(any())).thenReturn(bucket.s3);
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        body.put("status","ENABLED");
        body.put("secretKey","replacement");
        return new HistoricalCleanup(source,file,read,original,tenantA,body,bucket,mapper);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={true,false})
    void historicalProjectScopeIsRequiredEvenForAnUnboundConfigurationCreator(boolean bound) throws Exception {
        var fixture=migratedCleanup(bound);
        var source=fixture.source;
        var file=fixture.file;
        var body=fixture.body;
        var tenantA=fixture.tenantA;
        body.put("verifyCleanupAccess",true);
        jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=? AND merchant_no=?",user,tenantA);
        update(source,body).andExpect(status().isNotFound());
        verifyNoInteractions(clients);
        assertThat(journal(source)).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_publication_location WHERE file_id=? AND cleanup_replacement_generation IS NOT NULL",Integer.class,file)).isZero();
    }

    @Test
    void receiptOutsideItsProjectDirectoryCannotAuthorizeAProbe() throws Exception {
        var fixture=migratedCleanup(true);
        var source=fixture.source;
        var file=fixture.file;
        var body=fixture.body;
        jdbc.update("UPDATE tb_file_publication_location SET read_key='tenant/other/private/copy' WHERE file_id=?",file);
        body.put("verifyCleanupAccess",true);
        update(source,body).andExpect(status().isNotFound());
        verifyNoInteractions(clients);
    }

    @Test
    void revocationBlocksJournalRecoveryAndFinalGrant() throws Exception {
        var fixture=migratedCleanup(true);
        var source=fixture.source;
        var file=fixture.file;
        var body=fixture.body;
        var tenantA=fixture.tenantA;
        var bucket=fixture.bucket;
        var original=fixture.original;
        body.put("verifyCleanupAccess",true);
        update(source,body).andExpect(status().isConflict());
        passWindow(source);
        jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=? AND merchant_no=?",user,tenantA);
        clearInvocations(clients);
        mvc.perform(post(ROUTE+"/"+source+"/cleanup").header("Authorization",bearer)).andExpect(status().isNotFound());
        verifyNoInteractions(clients);
        jdbc.update("INSERT INTO sys_user_merchant_scope VALUES (?,?)",user,tenantA);
        var revocation=new java.util.concurrent.atomic.AtomicBoolean();
        bucket.beforeList=key->{
            var checkpoint=jdbc.queryForMap("SELECT CAST(probe_cleanup->>'$.scanIndex' AS UNSIGNED) AS current_entry,JSON_LENGTH(probe_cleanup->'$.entries') AS total FROM tb_aws_storage_config WHERE id=?",source);
            if (((Number)checkpoint.get("current_entry")).intValue()+1==((Number)checkpoint.get("total")).intValue() && revocation.compareAndSet(false,true))
                jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=? AND merchant_no=?",user,tenantA);
        };
        update(source,body).andExpect(status().isNotFound());
        assertThat(revocation).isTrue();
        assertThat(jdbc.queryForObject("SELECT cleanup_replacement_generation FROM tb_file_publication_location WHERE file_id=?",Long.class,file)).isNull();
        assertThat(stored(source).equals(original)).isTrue();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"policy","versioning","list-mpu","list-parts","abort","version-head","version-delete","version-list","already-aborted","disappeared","bound-disappeared"})
    void candidateMustProveEveryCleanupCapabilityBeforeReplacingAWorkingGrant(String scope) throws Exception {
        var fixture=migratedCleanup(true);
        var source=fixture.source;
        var file=fixture.file;
        var body=fixture.body;
        var bucket=fixture.bucket;
        body.put("verifyCleanupAccess",true);
        finishRotation(source,body).andExpect(status().isOk());
        String working=stored(source);
        Long saved=jdbc.queryForObject("SELECT cleanup_replacement_generation FROM tb_file_publication_location WHERE file_id=?",Long.class,file);
        assertThat(saved).isNotNull();
        var audit=jdbc.queryForMap("SELECT verified_by,CAST(verified_scope AS CHAR) AS scope FROM tb_file_cleanup_grant_verification WHERE storage_config_id=? AND route_generation=?",source,saved);
        assertThat(audit.get("verified_by")).isEqualTo("user:"+user);
        assertThat(audit.get("scope").toString()).contains("tenant/a/.file-center/published/old/","tenant/b");
        String probeAction=switch(scope) {
            case "policy" -> "getBucketPolicy";
            case "versioning" -> "getBucketVersioning";
            case "list-mpu" -> "listMultipartUploads";
            case "list-parts" -> "listParts";
            case "abort" -> "abortMultipartUpload";
            case "version-head" -> "headObject";
            case "version-delete" -> "deleteObject";
            default -> "listObjectVersions";
        };
        var deniedRequests=new java.util.concurrent.atomic.AtomicInteger();
        var limited=mock(S3Client.class,call->{
            Object request=call.getArguments().length==0?null:call.getArguments()[0];
            if (scope.equals("already-aborted") && request instanceof AbortMultipartUploadRequest abort) {
                bucket.s3.abortMultipartUpload(abort);
                deniedRequests.incrementAndGet();
                throw S3Exception.builder().statusCode(404).awsErrorDetails(
                        software.amazon.awssdk.awscore.exception.AwsErrorDetails.builder().errorCode("NoSuchUpload").build()).build();
            }
            if ((scope.equals("disappeared") || scope.equals("bound-disappeared")) && request instanceof ListObjectVersionsRequest list
                    && (scope.equals("bound-disappeared") ? list.prefix().startsWith("tenant/b/") : bucket.probeNonces.containsKey(list.prefix()))
                    && !bucket.versions.getOrDefault(list.prefix(),List.of()).isEmpty()) {
                bucket.markers.get(list.prefix()).clear();
                bucket.versions.get(list.prefix()).clear();
                deniedRequests.incrementAndGet();
            }
            boolean exactVersion=!(request instanceof HeadObjectRequest head) || head.versionId()!=null;
            if (!scope.equals("already-aborted") && !scope.endsWith("disappeared") && call.getMethod().getName().equals(probeAction) && exactVersion) {
                deniedRequests.incrementAndGet();
                throw S3Exception.builder().statusCode(403).build();
            }
            try { return call.getMethod().invoke(bucket.s3,call.getArguments()); }
            catch (java.lang.reflect.InvocationTargetException wrapped) { throw wrapped.getCause(); }
        });
        when(clients.create(any())).thenReturn(limited);
        body.put("secretKey","weaker-candidate");
        for (int attempt=0;attempt<4 && (deniedRequests.get()==0 || scope.equals("already-aborted") || scope.endsWith("disappeared"));attempt++) {
            var result=update(source,body);
            if (result.andReturn().getResponse().getStatus()!=409) break;
            if (journal(source)!=null) passWindow(source);
        }
        assertThat(deniedRequests.get()).as(probeAction).isPositive();
        assertThat(stored(source).equals(working)).isTrue();
        assertThat(jdbc.queryForObject("SELECT cleanup_replacement_generation FROM tb_file_publication_location WHERE file_id=?",Long.class,file)).isEqualTo(saved);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"bound-only","recover-all","unbound"})
    void historicalCleanupUsesItsSnapshotOrAnExplicitlyVerifiedReplacement(String scope) throws Exception {
        var fixture=migratedCleanup(!scope.equals("unbound"));
        var source=fixture.source;
        var file=fixture.file;
        var body=fixture.body;
        var bucket=fixture.bucket;
        var original=fixture.original;
        var read=fixture.read;
        var mapper=fixture.mapper;
        if (scope.equals("bound-only")) bucket.beforeList=key->{ if (!key.startsWith("tenant/b/")) throw S3Exception.builder().statusCode(403).build(); };
        if (scope.equals("recover-all")) {
            body.put("verifyCleanupAccess",true);
            bucket.beforeList=key->{ if (key.startsWith("tenant/a/")) throw S3Exception.builder().statusCode(403).build(); };
            update(source,body).andExpect(status().isConflict());
            assertThat(stored(source).equals(original)).isTrue();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_publication_location WHERE file_id=? AND cleanup_replacement_generation IS NOT NULL",Integer.class,file)).isZero();
            if (journal(source)!=null) passWindow(source);
            bucket.beforeList=key->{};
        }
        finishRotation(source,body).andExpect(status().isOk());
        boolean recover=!scope.equals("bound-only");
        if (recover) assertThat(bucket.written).anyMatch(k->k.startsWith("tenant/a/objects/2026/01/"))
                .anyMatch(k->k.startsWith("tenant/a/.file-center/published/old/"));
        if (!scope.equals("unbound")) assertThat(bucket.written).anyMatch(k->k.startsWith("tenant/b/objects/"));
        String replacement=stored(source);
        if (scope.equals("recover-all")) {
            body.remove("verifyCleanupAccess");
            body.put("secretKey","later-project-b-only");
            bucket.beforeList=key->{ if (!key.startsWith("tenant/b/")) throw S3Exception.builder().statusCode(403).build(); };
            finishRotation(source,body).andExpect(status().isOk());
            assertThat(stored(source).equals(replacement)).isFalse();
        }
        var attempted=new ArrayList<String>();
        var deletion=mock(com.ruoyi.aws.storage.S3ObjectGateway.class);
        doAnswer(call->{
            var route=call.<com.ruoyi.aws.domain.AwsStorageConfig>getArgument(0);
            String secret=route.getSecretKeyCiphertext();
            attempted.add(secret);
            if (recover && original.equals(secret) || !recover && !original.equals(secret)) throw S3Exception.builder().statusCode(403).build();
            return null;
        }).when(deletion).removePlanned(any(),any(),eq(read),eq("version"),eq("etag"),eq("etag"));
        var fileRow=application.getBean(com.ruoyi.aws.mapper.FileObjectMapper.class).selectById(file);
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(application.getBean(com.ruoyi.aws.service.PublicationLocations.class),
                "removeFailedSnapshots",deletion,mapper.selectById(source),fileRow);
        assertThat(attempted.equals(recover ? List.of(original,replacement) : List.of(original))).isTrue();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={true,false})
    void lostHistoricalProbePutReceiptCanBeReconciledWithoutQualifyingTheCandidate(boolean literalNull) throws Exception {
        var f=migratedCleanup(false);
        f.bucket.literalNull=literalNull;
        f.bucket.ambiguous=true;
        update(f.source,f.body).andExpect(status().isServiceUnavailable());
        String key=f.bucket.written.getFirst();
        assertThat(journal(f.source)).contains(key);
        if (!literalNull) {
            f.bucket.versions.put(key,new ArrayList<>(List.of("copy-successor")));
            doAnswer(call->HeadObjectResponse.builder().versionId("copy-successor").contentLength(1L).eTag("probe-etag")
                    .metadata(Map.of("cleanup-probe",f.bucket.probeNonces.get(key)))
                    .checksumSHA256("S/USLzRFVMU73i67jNK349FgCtYxw4Wl18ziPHeFRZo=").build()).when(f.bucket.s3)
                    .headObject(argThat((HeadObjectRequest r)->r!=null && key.equals(r.key())));
        }
        f.bucket.ambiguous=false;
        passWindow(f.source);
        mvc.perform(post(ROUTE+"/"+f.source+"/cleanup").header("Authorization",bearer)).andExpect(status().isConflict());
        passWindow(f.source);
        mvc.perform(post(ROUTE+"/"+f.source+"/cleanup").header("Authorization",bearer)).andExpect(status().isOk());
        assertThat(journal(f.source)).isNull();
        if (literalNull) assertThat(f.bucket.versions.get(key)).isEmpty();
        else {
            assertThat(f.bucket.versions.get(key)).containsExactly("copy-successor");
            assertThat(jdbc.queryForObject("SELECT CAST(evidence AS CHAR) FROM tb_storage_probe_review WHERE storage_config_id=?",String.class,f.source))
                    .contains(key,"copy-successor");
        }
        assertThat(stored(f.source).equals(f.original)).isTrue();
        assertThat(jdbc.queryForObject("SELECT cleanup_replacement_generation FROM tb_file_publication_location WHERE file_id=?",Long.class,f.file)).isNull();
        finishRotation(f.source,f.body).andExpect(status().isOk());
    }

    @Test
    void ambiguousProbeVersionsAreHandedOffWhileTheNextVerificationCanStart() throws Exception {
        var f=migratedCleanup(false);
        f.bucket.ambiguous=true;
        update(f.source,f.body).andExpect(status().isServiceUnavailable());
        String key=f.bucket.written.getFirst();
        f.bucket.versions.get(key).add("copied-successor");
        f.bucket.ambiguous=false;
        passWindow(f.source);
        mvc.perform(post(ROUTE+"/"+f.source+"/cleanup").header("Authorization",bearer)).andExpect(status().isConflict());
        passWindow(f.source);
        mvc.perform(post(ROUTE+"/"+f.source+"/cleanup").header("Authorization",bearer)).andExpect(status().isOk());
        assertThat(journal(f.source)).isNull();
        assertThat(f.bucket.versions.get(key)).containsExactly("acknowledged","copied-successor");
        assertThat(jdbc.queryForObject("SELECT CAST(evidence AS CHAR) FROM tb_storage_probe_review WHERE storage_config_id=?",String.class,f.source))
                .contains(key,"copied-successor","storage-example");
        assertThat(stored(f.source).equals(f.original)).isTrue();
        finishRotation(f.source,f.body).andExpect(status().isOk());
    }

    @Test
    void rotationRequiresAllProjectRootsAndPersistsCleanupBeforeEachPut() throws Exception {
        var body=request();
        long config=create(body);
        String original=stored(config);
        for (String root : List.of("tenant/a/", "tenant/b/")) {
            jdbc.update("""
                INSERT INTO tb_storage_project(merchant_no,project_code,project_name,storage_config_id,root_prefix,currency,created_by,updated_by)
                VALUES (?, 'A','A',?,?,'USD','actor','actor')
                """,scopedMerchant(),config,root);
        }
        body.put("status","ENABLED");
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        var bucket=new ProbeBucketFixture();
        when(clients.create(any())).thenReturn(bucket.s3);
        bucket.beforePut=key -> {
            assertThat(journal(config)).contains(key,"CLEANUP_PENDING");
            if (!key.contains(".file-center/credential-check/")) throw S3Exception.builder().statusCode(403).build();
        };
        update(config,body).andExpect(status().isConflict());
        assertThat(original.equals(stored(config))).isTrue();
        expireProbe(config);
        bucket.beforePut=key -> assertThat(key).matches("tenant/[ab]/objects/[0-9]{4}/[0-9]{2}/[0-9a-f-]{36}");
        finishRotation(config,body).andExpect(status().isOk());
        assertThat(bucket.written).anyMatch(k->k.startsWith("tenant/a/")).anyMatch(k->k.startsWith("tenant/b/"));
        assertThat(bucket.versions.values()).allMatch(List::isEmpty);
        assertThat(bucket.markers.values()).allMatch(List::isEmpty);
        assertThat(journal(config)).isNull();
        verify(bucket.s3,never()).getObject(any(GetObjectRequest.class));
    }

    @Test
    void ambiguousCommittedPutSurvivesRestartAndHandsUnownedVersionsToReview() throws Exception {
        var body=request(); long config=create(body);
        body.put("status","ENABLED");
        var bucket=new ProbeBucketFixture();
        when(clients.create(any())).thenReturn(bucket.s3);
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        bucket.ambiguous=true;
        update(config,body).andExpect(status().isServiceUnavailable());
        String pending=journal(config);
        assertThat(pending).contains("CLEANUP_PENDING",bucket.written.getFirst());
        assertThat(pending.contains((String)body.get("accessKey")) || pending.contains((String)body.get("secretKey"))).isFalse();
        var view=mvc.perform(get(ROUTE+"/"+config).header("Authorization",bearer))
                .andExpect(jsonPath("$.data.lastTestResult").value("CLEANUP_PENDING")).andReturn().getResponse().getContentAsString();
        assertThat(view.contains(bucket.written.getFirst())).isFalse();
        mvc.perform(delete(ROUTE+"/"+config).header("Authorization",bearer)).andExpect(status().isConflict());
        body.keySet().removeAll(List.of("accessKey","secretKey"));
        body.put("status","DISABLED");
        update(config,body).andExpect(status().isConflict());
        expireProbe(config);
        bucket.denyDelete=true;
        mvc.perform(post(ROUTE+"/"+config+"/cleanup").header("Authorization",bearer)).andExpect(status().isConflict());
        assertThat(journal(config)).contains("retried","acknowledged","marker");
        expireProbe(config);
        bucket.denyDelete=false;
        // Build a fresh verification service and journal reader. Only MySQL and the simulated bucket survive.
        try (var restart = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            restart.setParent(application);
            restart.scan("com.ruoyi.aws.service");
            restart.refresh();
            setOperator();
            var service = restart.getBean(com.ruoyi.aws.service.AwsStorageConfigService.class);
            assertThat(journal(config)).contains("CLEANUP_TOMBSTONE");
            passWindow(config);
            assertThat(service.cleanupProbe(config).message()).isEqualTo("CLEANUP_SUCCEEDED");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        assertThat(journal(config)).isNull();
        assertThat(bucket.written).hasSize(1);
        assertThat(bucket.versions.get(bucket.written.getFirst())).contains("retried","acknowledged");
        assertThat(bucket.markers.get(bucket.written.getFirst())).contains("marker");
    }

    private String journal(long config) {
        return jdbc.queryForObject("SELECT CAST(probe_cleanup AS CHAR) FROM tb_aws_storage_config WHERE id=?",String.class,config);
    }
    private void expireProbe(long config) {
        jdbc.update("UPDATE tb_aws_storage_config SET probe_cleanup=JSON_SET(probe_cleanup,'$.expiresAt',0) WHERE id=?",config);
    }

    private void passWindow(long id) {
        jdbc.update("UPDATE tb_aws_storage_config SET probe_cleanup=JSON_SET(probe_cleanup,'$.expiresAt',0,'$.reconcileUntil',0) WHERE id=?",id);
    }

    @Test
    void lateWriterWithoutADurableReceiptIsHandedOffAfterFirstEmptyScan() throws Exception {
        var body=request(); long id=create(body); body.put("status","ENABLED");
        var bucket=new ProbeBucketFixture();
        when(clients.create(any())).thenReturn(bucket.s3);
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        var before=new java.util.concurrent.CountDownLatch(1);
        var resume=new java.util.concurrent.CountDownLatch(1);
        bucket.beforePut=key -> {
            before.countDown();
            try { if (!resume.await(20,java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("writer timed out"); }
            catch(InterruptedException interrupted) { throw new AssertionError(interrupted); }
        };
        try(var executor=java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var writer=executor.submit(() -> update(id,body).andReturn().getResponse().getStatus());
            try {
                assertThat(before.await(20,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                expireProbe(id);
                mvc.perform(post(ROUTE+"/"+id+"/cleanup").header("Authorization",bearer)).andExpect(status().isConflict());
                assertThat(journal(id)).contains("CLEANUP_TOMBSTONE");
            } finally { resume.countDown(); }
            assertThat(writer.get(20,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(409);
        }
        mvc.perform(post(ROUTE+"/"+id+"/cleanup").header("Authorization",bearer)).andExpect(status().isConflict());
        assertThat(bucket.versions.get(bucket.written.getFirst())).contains("retried","acknowledged");
        assertThat(bucket.markers.get(bucket.written.getFirst())).contains("marker");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_storage_probe_review WHERE storage_config_id=?",Integer.class,id)).isOne();
        assertThat(journal(id)).contains("CLEANUP_TOMBSTONE");
        passWindow(id);
        mvc.perform(post(ROUTE+"/"+id+"/cleanup").header("Authorization",bearer)).andExpect(status().isOk());
        assertThat(journal(id)).isNull();
    }

    @Test
    void moreThanOnePageVerifiesAllRootsAndOnlyTheOriginalCandidateCanInstall() throws Exception {
        var body=request(); long id=create(body); body.put("status","ENABLED");
        String merchant=scopedMerchant();
        for(int n=0;n<35;n++) jdbc.update("""
            INSERT INTO tb_storage_project(merchant_no,project_code,project_name,storage_config_id,root_prefix,currency,created_by,updated_by)
            VALUES (?,?, 'A',?,?,'USD','actor','actor')
            """,merchant,"P"+n,id,"root/"+n+"/");
        var bucket=new ProbeBucketFixture();
        when(clients.create(any())).thenReturn(bucket.s3);
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        String original=stored(id);
        update(id,body).andExpect(status().isConflict());
        assertThat(bucket.written).hasSize(32);
        assertThat(stored(id)).isEqualTo(original);
        passWindow(id);
        update(id,body).andExpect(status().isConflict());
        assertThat(journal(id)).isNull();
        var other=new HashMap<>(body); other.put("secretKey",UUID.randomUUID().toString());
        update(id,other).andExpect(status().isConflict());
        update(id,body).andExpect(status().isConflict());
        assertThat(bucket.written).hasSize(35);
        passWindow(id);
        update(id,body).andExpect(status().isOk());
        assertThat(original.equals(stored(id))).isFalse();
    }

    private org.springframework.test.web.servlet.ResultActions finishRotation(long id,Map<String,Object> request) throws Exception {
        for (int attempt = 0; attempt < 6; attempt++) {
            var result = update(id,request);
            if (result.andReturn().getResponse().getStatus() != 409) return result;
            if (journal(id) != null) passWindow(id);
        }
        throw new AssertionError("Verified rotation did not finish after reconciliation");
    }

    @Test
    void staleObservedJournalCannotClaimNewDestinationOrDeleteItsObject() throws Exception {
        var body=request(); long id=create(body); body.put("status","ENABLED");
        var bucket=new ProbeBucketFixture();
        when(clients.create(any())).thenReturn(bucket.s3);
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        update(id,body).andExpect(status().isConflict());
        var mapper = application.getBean(com.ruoyi.aws.mapper.AwsStorageConfigMapper.class);
        var stale = mapper.selectVisible(id,user,true);
        passWindow(id);
        update(id,body).andExpect(status().isOk());
        var edit=new HashMap<>(body);
        edit.keySet().removeAll(List.of("accessKey","secretKey"));
        edit.put("bucket","changed-destination");
        update(id,edit).andExpect(status().isOk());
        body.put("bucket","changed-destination");
        bucket.ambiguous=true;
        update(id,body).andExpect(status().isServiceUnavailable());
        String next=journal(id), newKey=bucket.written.getLast();
        assertThat(bucket.versions.get(newKey)).isNotEmpty();
        clearInvocations(clients,bucket.s3);
        try {
            setOperator();
            var checks=application.getBean("storageConnectionCheck");
            // Resume exactly the snapshot observed before the prior operation finished.
            assertThatThrownBy(() -> org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                    checks,"recover",stale,null,null,null)).isInstanceOf(com.ruoyi.aws.service.StorageFailure.class);
            verifyNoInteractions(clients,bucket.s3);
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        assertThat(journal(id)).isEqualTo(next);
        assertThat(bucket.versions.get(newKey)).isNotEmpty();
    }

    @Test
    void membershipChangeBetweenPagesInvalidatesTheSavedCandidateProof() throws Exception {
        var body=request(); long id=create(body); body.put("status","ENABLED");
        String merchant=scopedMerchant();
        String insertProject="""
            INSERT INTO tb_storage_project(merchant_no,project_code,project_name,storage_config_id,root_prefix,currency,created_by,updated_by)
            VALUES (?,?, 'A',?,?,'USD','actor','actor')
            """;
        for(int n=0;n<33;n++) jdbc.update(insertProject,merchant,"P"+n,id,"r/"+n+"/");
        var bucket=new ProbeBucketFixture();
        when(clients.create(any())).thenReturn(bucket.s3);
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        String original=stored(id);
        update(id,body).andExpect(status().isConflict());
        passWindow(id);
        update(id,body).andExpect(status().isConflict());
        var added = new com.ruoyi.aws.domain.StorageProject();
        added.setMerchantNo(merchant);
        added.setProjectCode("NEW");
        added.setProjectName("New");
        added.setStorageConfigId(id);
        added.setRootPrefix("r/new/");
        added.setCurrency("USD");
        added.setCreatedBy("actor");
        long expected = jdbc.queryForObject("SELECT config_version FROM tb_aws_storage_config WHERE id=?",Long.class,id);
        var projects = application.getBean(com.ruoyi.aws.mapper.StorageProjectMapper.class);
        assertThat(projects.insertVerified(added,expected)).isOne();
        update(id,body).andExpect(status().isConflict());
        assertThat(stored(id)).isEqualTo(original);
        assertThat(journal(id)).isNull();
        assertThat(bucket.written).hasSize(32);
    }

    @Test
    void finalScanResumesAfterAProjectDependencyTimeout() throws Exception {
        var body=request(); long id=create(body); body.put("status","ENABLED");
        String merchant=scopedMerchant();
        for(String root : List.of("one","two")) jdbc.update("""
            INSERT INTO tb_storage_project(merchant_no,project_code,project_name,storage_config_id,root_prefix,currency,created_by,updated_by)
            VALUES (?,?, 'A',?,?,'USD','actor','actor')
            """,merchant,root,id,root+"/");
        var bucket=new ProbeBucketFixture();
        when(clients.create(any())).thenReturn(bucket.s3);
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        update(id,body).andExpect(status().isConflict());
        passWindow(id);
        bucket.beforeList=key -> {
            if (key.startsWith("two/")) throw SdkClientException.create("unavailable",new java.net.SocketTimeoutException());
        };
        update(id,body).andExpect(status().isServiceUnavailable());
        var remainder=new ArrayList<String>();
        bucket.beforeList=remainder::add;
        update(id,body).andExpect(status().isOk());
        assertThat(remainder).isNotEmpty().allMatch(key->key.startsWith("two/"));
    }

    @Test
    void lateDiscoveryExtendsWindowBeforeDeleteEvenWhenNextListTimesOut() throws Exception {
        var body=request(); long id=create(body); body.put("status","ENABLED");
        String merchant=scopedMerchant();
        for(String root : List.of("one","two")) jdbc.update("""
            INSERT INTO tb_storage_project(merchant_no,project_code,project_name,storage_config_id,root_prefix,currency,created_by,updated_by)
            VALUES (?,?, 'A',?,?,'USD','actor','actor')
            """,merchant,root,id,root+"/");
        var bucket=new ProbeBucketFixture();
        when(clients.create(any())).thenReturn(bucket.s3);
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        update(id,body).andExpect(status().isConflict());
        passWindow(id);
        String late=bucket.written.getLast();
        bucket.versions.get(late).add("late-version");
        var beforeDelete=new ArrayList<String>();
        bucket.beforeDelete=key -> beforeDelete.add(journal(id));
        bucket.beforeList=key -> {
            if (key.equals(late) && !beforeDelete.isEmpty())
                throw SdkClientException.create("injected",new java.net.SocketTimeoutException());
        };
        update(id,body).andExpect(status().isServiceUnavailable());
        assertThat(bucket.versions.get(late)).isEmpty();
        bucket.beforeList=key -> {};
        try (var restart=new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            restart.setParent(application);
            restart.scan("com.ruoyi.aws.service");
            restart.refresh();
            setOperator();
            var service=restart.getBean(com.ruoyi.aws.service.AwsStorageConfigService.class);
            assertThatThrownBy(() -> service.cleanupProbe(id)).isInstanceOf(com.ruoyi.aws.service.StorageFailure.class);
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        var checkpoint=json.readTree(beforeDelete.getFirst());
        assertThat(checkpoint.path("reconcileUntil").asLong()).isGreaterThan(System.currentTimeMillis()+150_000);
        assertThat(checkpoint.path("scanIndex").asInt()).isZero();
        assertThat(checkpoint.path("scanningFinal").asBoolean()).isFalse();
        assertThat(journal(id)).contains("CLEANUP_TOMBSTONE","late-version");
        passWindow(id);
        update(id,body).andExpect(status().isOk());
    }

    @Test
    void ordinaryTestResumesPerActorAtLastVerifiedRootAndInvalidatesOnMembershipChange() throws Exception {
        long id=create(request());
        String merchant=scopedMerchant();
        for(int n=0;n<36;n++) jdbc.update("""
            INSERT INTO tb_storage_project(merchant_no,project_code,project_name,storage_config_id,root_prefix,currency,created_by,updated_by)
            VALUES (?,?, 'A',?,?,'USD','actor','actor')
            """,merchant,"P"+n,id,"r"+n+"/");
        var bucket=new ProbeBucketFixture();
        when(clients.create(any())).thenReturn(bucket.s3);
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        long originalUser=user;
        java.util.function.Consumer<String> cutoff=key -> {
            if (key.startsWith("r34/")) throw SdkClientException.create("injected",new java.net.SocketTimeoutException());
        };
        bucket.beforeList=cutoff;
        mvc.perform(post(ROUTE+"/"+id+"/test").header("Authorization",bearer)).andExpect(status().isServiceUnavailable());
        operator();
        jdbc.update("INSERT INTO sys_user_merchant_scope VALUES (?,?)",user,merchant);
        var other=new ArrayList<String>();
        bucket.beforeList=key -> {other.add(key); cutoff.accept(key);};
        mvc.perform(post(ROUTE+"/"+id+"/test").header("Authorization",bearer)).andExpect(status().isServiceUnavailable());
        assertThat(other.getFirst()).startsWith("r0/");
        var retried=new ArrayList<String>();
        bucket.beforeList=retried::add;
        String progress = jdbc.queryForObject("SELECT CAST(read_probe_progress AS CHAR) FROM tb_aws_storage_config WHERE id=?",String.class,id);
        assertThat(json.readTree(progress).path("users").size()).isEqualTo(2);
        try (var restart=new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            restart.setParent(application);
            restart.scan("com.ruoyi.aws.service");
            restart.refresh();
            setOperator(originalUser);
            var service=restart.getBean(com.ruoyi.aws.service.AwsStorageConfigService.class);
            assertThat(service.testConnection(id).message()).isEqualTo("REACHABLE_READ_ONLY");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        assertThat(retried).hasSize(2);
        assertThat(retried.getFirst()).startsWith("r34/");
        var added = new com.ruoyi.aws.domain.StorageProject();
        added.setMerchantNo(merchant); added.setProjectCode("NEW"); added.setProjectName("New");
        added.setStorageConfigId(id); added.setRootPrefix("new/"); added.setCurrency("USD"); added.setCreatedBy("actor");
        long generation=jdbc.queryForObject("SELECT config_version FROM tb_aws_storage_config WHERE id=?",Long.class,id);
        assertThat(application.getBean(com.ruoyi.aws.mapper.StorageProjectMapper.class).insertVerified(added,generation)).isOne();
        retried.clear();
        mvc.perform(post(ROUTE+"/"+id+"/test").header("Authorization",bearer)).andExpect(jsonPath("$.data.success").value(true));
        assertThat(retried).hasSize(37);
        assertThat(retried.getFirst()).startsWith("r0/");
        assertThat(bucket.written).isEmpty();
    }

    @Test
    void sameAccountReplacementCanCleanInterruptedFirstBindingAndMustVerifyRotationFromScratch() throws Exception {
        var body=request(); long id=create(body); body.put("status","ENABLED");
        String stored=stored(id);
        var bucket=new ProbeBucketFixture();
        when(clients.create(any())).thenReturn(bucket.s3);
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        try {
            setOperator();
            var service=application.getBean(com.ruoyi.aws.service.AwsStorageConfigService.class);
            assertThatThrownBy(() -> service.verifyForBinding(id,"first/root/")).isInstanceOf(com.ruoyi.aws.service.StorageFailure.class);
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        assertThat(json.readTree(journal(id)).path("pageVerified").asBoolean()).isTrue();
        String key=bucket.written.getFirst();
        bucket.versions.get(key).add("late-retry");
        bucket.denyDelete=true;
        body.put("accessKey",UUID.randomUUID().toString());
        body.put("secretKey",UUID.randomUUID().toString());
        String authorizedBearer=bearer;
        long authorizedUser=user;
        operator();
        clearInvocations(clients);
        update(id,body).andExpect(status().isNotFound());
        verifyNoInteractions(clients);
        bearer=authorizedBearer;
        user=authorizedUser;
        when(clients.accountId(any(),any())).thenReturn("987654321098");
        update(id,body).andExpect(status().isConflict());
        assertThat(bucket.versions.get(key)).isNotEmpty();
        when(clients.accountId(any(),any())).thenAnswer(call -> {
            var row=call.<com.ruoyi.aws.domain.AwsStorageConfig>getArgument(0);
            if (stored.equals(row.getSecretKeyCiphertext())) throw S3Exception.builder().statusCode(403).build();
            return "123456789012";
        });
        update(id,body).andExpect(status().isConflict());
        assertThat(bucket.versions.get(key)).isNotEmpty();
        assertThat(stored(id)).isEqualTo(stored);
        bucket.denyDelete=false;
        update(id,body).andExpect(status().isConflict());
        assertThat(bucket.versions.get(key)).isEmpty();
        passWindow(id);
        update(id,body).andExpect(status().isConflict());
        assertThat(journal(id)).isNull();
        assertThat(stored(id)).isEqualTo(stored);
        var rename = new HashMap<>(body);
        rename.keySet().removeAll(List.of("accessKey","secretKey"));
        rename.put("name","Recovered configuration");
        update(id,rename).andExpect(status().isOk());
        // A cleanup-only operator may hand fresh verification to another same-account credential.
        body.put("accessKey",UUID.randomUUID().toString());
        body.put("secretKey",UUID.randomUUID().toString());
        update(id,body).andExpect(status().isConflict());
        assertThat(bucket.written).hasSize(2);
        assertThat(bucket.written.getLast()).startsWith(".file-center/credential-check/");
        passWindow(id);
        update(id,body).andExpect(status().isOk());
        assertThat(stored(id)).isNotEqualTo(stored);
    }

    private void setOperator() { setOperator(user); }

    private void setOperator(long operatorId) {
        var auth = org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(
                new LoginUser(operatorId,"test-operator",Set.of("aws:project:add")),null,List.of());
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @Test
    void firstBindingPinsVerifiedAccountAndReturnsCurrentVersionWithoutPriorConnectionTest() throws Exception {
        long id = create(request());
        var bucket = new ProbeBucketFixture();
        when(clients.create(any())).thenReturn(bucket.s3);
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        try {
            setOperator();
            var service = application.getBean(com.ruoyi.aws.service.AwsStorageConfigService.class);
            assertThatThrownBy(() -> service.verifyForBinding(id,"first/project/")).isInstanceOf(com.ruoyi.aws.service.StorageFailure.class);
            passWindow(id);
            long version = service.verifyForBinding(id,"first/project/");
            assertThat(version).isPositive().isEqualTo(jdbc.queryForObject(
                    "SELECT config_version FROM tb_aws_storage_config WHERE id=?",Long.class,id));
            assertThat(jdbc.queryForObject("SELECT verified_account_id FROM tb_aws_storage_config WHERE id=?",String.class,id))
                    .isEqualTo("123456789012");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void sameAccountReplacementCanRecoverWhenStoredCredentialsHaveLostCleanupAccess() throws Exception {
        var body = request();
        long id = create(body);
        String old = stored(id);
        body.put("status","ENABLED");
        var bucket = new ProbeBucketFixture();
        var denied = new ProbeBucketFixture();
        denied.denyList = true;
        when(clients.create(any())).thenAnswer(call -> old.equals(call.<com.ruoyi.aws.domain.AwsStorageConfig>getArgument(0).getSecretKeyCiphertext())
                ? denied.s3 : bucket.s3);
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        bucket.ambiguous = true;
        update(id,body).andExpect(status().isServiceUnavailable());
        expireProbe(id);
        when(clients.accountId(any(),any())).thenReturn("987654321098");
        update(id,body).andExpect(status().isConflict());
        assertThat(journal(id)).isNotNull();
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        bucket.ambiguous = false;
        finishRotation(id,body).andExpect(status().isOk());
        assertThat(journal(id)).isNull();
        assertThat(bucket.versions.get(bucket.written.getFirst())).contains("acknowledged");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_storage_probe_review WHERE storage_config_id=?",Integer.class,id)).isOne();
    }

    @Test
    void reachableTestDoesNotApproveProposedRootAndFailedDeleteRetainsAcknowledgment() throws Exception {
        var body = request();
        long id = create(body);
        var bucket = new ProbeBucketFixture();
        when(clients.create(any())).thenReturn(bucket.s3);
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        bucket.denyList = true;
        mvc.perform(post(ROUTE+"/"+id+"/test").header("Authorization",bearer))
                .andExpect(jsonPath("$.data.success").value(false)).andExpect(jsonPath("$.data.message").value("FORBIDDEN"));
        assertThat(journal(id)).isNull();
        bucket.denyList = false;
        mvc.perform(post(ROUTE+"/"+id+"/test").header("Authorization",bearer))
                .andExpect(jsonPath("$.data.message").value("REACHABLE_READ_ONLY"));
        assertThat(bucket.written).isEmpty();
        bucket.denyDelete = true;
        var service = application.getBean(com.ruoyi.aws.service.AwsStorageConfigService.class);
        try {
            setOperator();
            assertThatThrownBy(() -> service.verifyForBinding(id,"merchant/one/")).isInstanceOf(com.ruoyi.aws.service.StorageFailure.class);
            var receipt=json.readTree(journal(id)).path("entries").get(0);
            assertThat(receipt.path("acknowledgedVersion").asText()).isEqualTo("acknowledged");
            assertThat(receipt.path("key").asText()).startsWith("merchant/one/");
            assertThat(receipt.path("deleteMarkers").toString()).contains("marker");
            bucket.denyDelete = false;
            for (int step = 0; step < 3; step++) {
                assertThatThrownBy(() -> service.verifyForBinding(id,"merchant/one/")).isInstanceOf(com.ruoyi.aws.service.StorageFailure.class);
                if (journal(id) != null) passWindow(id);
            }
            assertThat(service.verifyForBinding(id,"merchant/one/")).isPositive();
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        assertThat(journal(id)).isNull();
        assertThat(bucket.written).hasSize(2);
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
        when(clients.accountId(any(),any())).thenReturn("123456789012");
        var bucket = new ProbeBucketFixture();
        when(clients.create(any())).thenReturn(bucket.s3);
        bucket.beforePut = ignored -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            jdbc.update("UPDATE tb_aws_storage_config SET config_version=config_version+1,name='Concurrent' WHERE id=?",id);
        };
        update(id,body).andExpect(status().isConflict());
        assertThat(original.equals(stored(id))).isTrue();
        mvc.perform(get(ROUTE+"/"+id).header("Authorization",bearer)).andExpect(jsonPath("$.data.name").value("Concurrent"));
    }
}
