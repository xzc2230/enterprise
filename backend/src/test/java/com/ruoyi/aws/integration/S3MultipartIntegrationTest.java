package com.ruoyi.aws.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.ruoyi.aws.service.ProjectHttpFixture;
import com.ruoyi.aws.service.AwsMultipartUploadService;
import com.ruoyi.aws.storage.S3BatchChecksum;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.ruoyi.aws.storage.AwsCredentialCipher;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestPropertySource(properties="aws.upload.recovery-delay-ms=3600000")
class S3MultipartIntegrationTest extends ProjectHttpFixture {
    static final GenericContainer<?> S3 = new GenericContainer<>("localstack/localstack:3.8.1")
            .withExposedPorts(4566).withEnv("SERVICES","s3").waitingFor(Wait.forHttp("/_localstack/health"));
    static { S3.start(); }
    static String endpoint() { return "http://"+S3.getHost()+":"+S3.getMappedPort(4566); }
    @DynamicPropertySource static void storage(DynamicPropertyRegistry r) {
        r.add("aws.storage.allowed-endpoints",S3MultipartIntegrationTest::endpoint);
        r.add("aws.storage.allow-local-endpoints",()->true);
    }
    @Autowired AwsCredentialCipher cipher;
    @Autowired AwsMultipartUploadService uploads;
    @MockBean S3BatchChecksum batch;
    @Autowired com.ruoyi.aws.mapper.FileObjectMapper files;
    @Autowired com.ruoyi.aws.mapper.FileOperationTaskMapper tasks;
    @Autowired com.ruoyi.aws.mapper.StorageProjectMapper projects;
    @Autowired com.ruoyi.aws.service.MigrationCopyVerifier migrationCopies;
    @Autowired com.ruoyi.aws.service.PublicationLocations locations;
    @Autowired com.ruoyi.aws.service.AwsReconciliationService maintenance;
    @Autowired com.ruoyi.aws.mapper.AwsStorageConfigMapper configs;
    @TempDir Path temp;

    private void reserve(S3Client storage,String bucket) throws java.io.IOException {
        var policy=Files.readString(Path.of("..","docker","aws","file-center-reserved-prefix-policy.json"))
                .replace("YOUR_PROJECT_ROOT","*").replace("YOUR_ACCOUNT_ID","000000000000")
                .replace("YOUR_BUCKET",bucket).replace("YOUR_FILE_CENTER_USER_PATH","FileCenter");
        storage.putBucketPolicy(r->r.bucket(bucket).policy(policy));
    }

    JsonNode postUpload(String path,Object body,String key,int expected) throws Exception {
        var request = post("/api/aws/uploads/"+path).header("Authorization",token).header("Idempotency-Key",key);
        if (body != null) request.contentType("application/json").content(json.writeValueAsBytes(body));
        var result=mvc.perform(request).andReturn();
        if (result.getResponse().getStatus()!=expected)
            throw new AssertionError("Upload "+path+" expected "+expected+" but received "+result.getResponse().getStatus(),result.getResolvedException());
        byte[] bytes=result.getResponse().getContentAsByteArray();
        return bytes.length == 0 ? null : json.readTree(bytes).get("data");
    }

    @org.springframework.boot.test.mock.mockito.SpyBean com.ruoyi.aws.storage.S3ObjectGateway gateway;
    @org.springframework.boot.test.mock.mockito.SpyBean com.ruoyi.aws.storage.S3ClientFactory clientFactory;
    @Autowired org.springframework.context.ApplicationContext application;

    @Test void permanentDeleteRemovesManagedS3VersionsAndFolderMarkerOnly() throws Exception {
        String bucket="permanent-"+UUID.randomUUID();
        try (var client=S3Client.builder().endpointOverride(URI.create(endpoint())).forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test","test")))
                .region(Region.US_EAST_1).build()) {
            client.createBucket(r->r.bucket(bucket));
            client.putBucketVersioning(r->r.bucket(bucket).versioningConfiguration(v->v.status("Enabled")));
            jdbc.update("""
                    UPDATE tb_aws_storage_config SET endpoint=?,bucket=?,verified_account_id='000000000000',
                        path_style_access=true,access_key_ciphertext=?,secret_key_ciphertext=? WHERE id=?
                    """,endpoint(),bucket,cipher.encrypt("test"),cipher.encrypt("test"),config);
            var project=created();
            long projectId=project.get("id").asLong(),rootId=project.get("rootFolderId").asLong();
            var response=mvc.perform(post("/api/aws/folders").header("Authorization",token).contentType("application/json")
                            .content(json.writeValueAsBytes(Map.of("projectId",projectId,"parentId",rootId,"folderName","obsolete"))))
                    .andExpect(status().isCreated()).andReturn().getResponse();
            long folderId=json.readTree(response.getContentAsByteArray()).at("/data/id").asLong();
            String prefix=projects.selectById(projectId).getRootPrefix()+"/objects/by-folder/obsolete/";
            String key=prefix+"managed.txt", unrelated=prefix+"outside-file-center.txt";
            var marker=client.headObject(r->r.bucket(bucket).key(prefix));
            var body=software.amazon.awssdk.core.sync.RequestBody.fromString("owned");
            var uploaded=client.putObject(r->r.bucket(bucket).key(key),body);
            client.putObject(r->r.bucket(bucket).key(unrelated),software.amazon.awssdk.core.sync.RequestBody.fromString("preserve"));
            jdbc.update("""
                    INSERT INTO tb_file_object(project_id,folder_id,storage_config_id,display_name,object_key,origin,status,
                        size_bytes,sha256,etag,object_version_id,physical_object_key,physical_version,physical_etag,created_by,updated_by)
                    VALUES (?,?,?,'managed.txt',?,'S3','AVAILABLE',5,REPEAT('a',64),?,?,?,?,?,'fixture','fixture')
                    """,projectId,folderId,config,key,uploaded.eTag(),uploaded.versionId(),key,uploaded.versionId(),uploaded.eTag());
            mvc.perform(delete("/api/aws/folders/"+folderId).header("Authorization",token)
                            .header("Idempotency-Key","delete-import").param("permanent","true"))
                    .andExpect(status().isAccepted());
            maintenance.retryDueOperations(java.time.Instant.now().plusSeconds(2),32);
            var versions=client.listObjectVersions(r->r.bucket(bucket).prefix(prefix));
            assertThat(versions.versions().stream().map(v->v.versionId()).toList())
                    .doesNotContain(uploaded.versionId(),marker.versionId());
            assertThat(versions.versions().stream().map(v->v.key()).toList()).containsExactly(unrelated);
            assertThat(versions.deleteMarkers()).isEmpty();
            assertThat(jdbc.queryForObject("SELECT status FROM tb_file_folder WHERE id=?",String.class,folderId)).isEqualTo("DELETED");
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void permanentlyDeletedFileCanBeUploadedAndDownloadedAtTheSameS3Key(boolean deleteFolder) throws Exception {
        String bucket="reuse-"+UUID.randomUUID();
        try (var client=S3Client.builder().endpointOverride(URI.create(endpoint())).forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test","test")))
                .region(Region.US_EAST_1).build()) {
            client.createBucket(r->r.bucket(bucket));
            client.putBucketVersioning(r->r.bucket(bucket).versioningConfiguration(v->v.status("Enabled")));
            jdbc.update("""
                    UPDATE tb_aws_storage_config SET endpoint=?,bucket=?,verified_account_id='000000000000',
                        path_style_access=true,access_key_ciphertext=?,secret_key_ciphertext=? WHERE id=?
                    """,endpoint(),bucket,cipher.encrypt("test"),cipher.encrypt("test"),config);
            var project=created();
            long projectId=project.path("id").asLong(),rootId=project.path("rootFolderId").asLong();
            long originalFolder=createReuseFolder(projectId,rootId);
            String prefix=projects.selectById(projectId).getRootPrefix()+"/objects/by-folder/recreated/";
            String name="original image.png",key=prefix+name;
            byte[] payload=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a0e0AAAAASUVORK5CYII=");
            HttpClient browser=HttpClient.newHttpClient();
            long original=uploadReusableFile(browser,projectId,originalFolder,name,payload,"first");
            String oldVersion=client.headObject(r->r.bucket(bucket).key(key)).versionId();
            assertThat(oldVersion).isNotBlank();

            String target=deleteFolder?"folders/"+originalFolder:"files/"+original;
            mvc.perform(delete("/api/aws/"+target).header("Authorization",token)
                            .header("Idempotency-Key","purge-original").param("permanent","true"))
                    .andExpect(status().isAccepted());
            maintenance.retryDueOperations(java.time.Instant.now().plusSeconds(2),32);
            assertThat(files.selectById(original).getStatus().name()).isEqualTo("DELETED");
            var afterPurge=client.listObjectVersions(r->r.bucket(bucket).prefix(prefix));
            assertThat(afterPurge.deleteMarkers()).isEmpty();
            assertThat(afterPurge.versions().stream().map(v->v.key()).toList())
                    .containsExactlyElementsOf(deleteFolder?List.of():List.of(prefix));

            long targetFolder=deleteFolder?createReuseFolder(projectId,rootId):originalFolder;
            if (deleteFolder) assertThat(targetFolder).isNotEqualTo(originalFolder);
            long replacement=uploadReusableFile(browser,projectId,targetFolder,name,payload,"second");
            assertThat(replacement).isNotEqualTo(original);
            assertThat(files.selectById(original).getObjectKey()).isEqualTo(key);
            assertThat(files.selectById(replacement).getObjectKey()).isEqualTo(key);
            var current=client.headObject(r->r.bucket(bucket).key(key));
            assertThat(current.versionId()).isNotEqualTo(oldVersion);
            assertThat(client.getObjectAsBytes(r->r.bucket(bucket).key(key)).asByteArray()).isEqualTo(payload);

            var detail=mvc.perform(get("/api/aws/files/"+replacement).header("Authorization",token))
                    .andExpect(status().isOk()).andReturn().getResponse();
            var saved=json.readTree(detail.getContentAsByteArray()).path("data");
            assertThat(saved.path("status").asText()).isEqualTo("AVAILABLE");
            var redirect=mvc.perform(get(URI.create(saved.path("downloadUrl").asText())))
                    .andExpect(status().isFound()).andReturn().getResponse();
            var download=browser.send(HttpRequest.newBuilder(URI.create(redirect.getRedirectedUrl())).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertThat(download.statusCode()).isEqualTo(200);
            assertThat(download.body()).isEqualTo(payload);

            String occupiedName="outside.png",occupiedKey=prefix+occupiedName;
            var outside=client.putObject(r->r.bucket(bucket).key(occupiedKey),
                    software.amazon.awssdk.core.sync.RequestBody.fromString("external object"));
            postUpload("initiate",Map.of("projectId",projectId,"folderId",targetFolder,"displayName",occupiedName,
                    "contentType","image/png","sizeBytes",payload.length,"sha256",sha256(payload)),"occupied",409);
            assertThat(client.headObject(r->r.bucket(bucket).key(occupiedKey)).versionId()).isEqualTo(outside.versionId());
        }
    }

    private long createReuseFolder(long projectId,long parentId) throws Exception {
        var response=mvc.perform(post("/api/aws/folders").header("Authorization",token).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("projectId",projectId,"parentId",parentId,"folderName","recreated"))))
                .andExpect(status().isCreated()).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray()).at("/data/id").asLong();
    }

    private long uploadReusableFile(HttpClient browser,long projectId,long folderId,String name,byte[] body,String requestKey) throws Exception {
        String sha=sha256(body);
        var session=postUpload("initiate",Map.of("projectId",projectId,"folderId",folderId,"displayName",name,
                "contentType","image/png","sizeBytes",body.length,"sha256",sha),requestKey,201);
        String upload=session.path("uploadId").asText();
        String url=postUpload(upload+"/parts/sign",Map.of("partNumber",1),"unused",200).path("url").asText();
        var part=browser.send(HttpRequest.newBuilder(URI.create(url)).PUT(HttpRequest.BodyPublishers.ofByteArray(body)).build(),
                HttpResponse.BodyHandlers.discarding());
        assertThat(part.statusCode()).isEqualTo(200);
        var complete=Map.of("sha256",sha,"parts",List.of(Map.of("partNumber",1,"etag",part.headers().firstValue("ETag").orElseThrow())));
        var completed=mvc.perform(post("/api/aws/uploads/"+upload+"/complete").header("Authorization",token)
                        .header("Idempotency-Key",requestKey).contentType("application/json").content(json.writeValueAsBytes(complete)))
                .andReturn().getResponse();
        assertThat(completed.getStatus()).isIn(200,202);
        long fileId=session.path("fileId").asLong();
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime()<deadline && files.selectById(fileId).getStatus().name().equals("UPLOADING")) {
            Thread.sleep(100);
        }
        assertThat(files.selectById(fileId).getStatus().name()).isEqualTo("AVAILABLE");
        return fileId;
    }

    private static String sha256(byte[] body) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
    }

    @Test void directoryManifestReadsTheSamePinnedS3ObjectAsTheDownloadButton() throws Exception {
        String bucket="manifest-"+UUID.randomUUID();
        try (var client=S3Client.builder().endpointOverride(URI.create(endpoint())).forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test","test")))
                .region(Region.US_EAST_1).build()) {
            client.createBucket(r->r.bucket(bucket));
            client.putBucketVersioning(r->r.bucket(bucket).versioningConfiguration(v->v.status("Enabled")));
            jdbc.update("""
                    UPDATE tb_aws_storage_config SET endpoint=?,bucket=?,verified_account_id='000000000000',
                        path_style_access=true,access_key_ciphertext=?,secret_key_ciphertext=?
                    WHERE id=?
                    """,endpoint(),bucket,cipher.encrypt("test"),cipher.encrypt("test"),config);
            var project=created();
            long projectId=project.get("id").asLong(),rootId=project.get("rootFolderId").asLong();
            String root=projects.selectById(projectId).getRootPrefix();
            String uploadKey=root+"/objects/by-folder/original.docx";
            String readKey=root+"/.file-center/published/fixture/generation/content";
            String verifiedContent="verified version";
            String checksum=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(verifiedContent.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            client.putObject(r->r.bucket(bucket).key(uploadKey),software.amazon.awssdk.core.sync.RequestBody.fromString("original upload"));
            var saved=client.putObject(r->r.bucket(bucket).key(readKey),
                    software.amazon.awssdk.core.sync.RequestBody.fromString(verifiedContent));
            client.putObject(r->r.bucket(bucket).key(readKey),software.amazon.awssdk.core.sync.RequestBody.fromString("new current version"));
            jdbc.update("""
                    INSERT INTO tb_file_object(project_id,folder_id,storage_config_id,display_name,object_key,published_object_key,
                        object_version_id,etag,origin,size_bytes,sha256,status,created_by,updated_by)
                    VALUES (?,?,?,'renamed.docx',?,?,?,?,'S3',?,?,'AVAILABLE','fixture','fixture')
                    """,projectId,rootId,config,uploadKey,readKey,saved.versionId(),saved.eTag(),
                    verifiedContent.length(),checksum);
            long fileId=jdbc.queryForObject("SELECT id FROM tb_file_object WHERE project_id=?",Long.class,projectId);
            var listed=mvc.perform(get("/api/aws/files/download-locations").header("Authorization",token)
                            .param("projectId",Long.toString(projectId)).param("folderId",Long.toString(rootId)))
                    .andExpect(status().isOk()).andReturn().getResponse();
            var entry=json.readTree(listed.getContentAsByteArray()).at("/data/items/0");
            assertThat(entry.get("key").asText()).isEqualTo(readKey);
            assertThat(entry.get("versionId").asText()).isEqualTo(saved.versionId());
            var fromManifest=client.getObjectAsBytes(r->r.bucket(entry.get("bucket").asText())
                    .key(entry.get("key").asText()).versionId(entry.get("versionId").asText())).asUtf8String();
            var detail=mvc.perform(get("/api/aws/files/"+fileId).header("Authorization",token))
                    .andExpect(status().isOk()).andReturn().getResponse();
            var downloadUrl=json.readTree(detail.getContentAsByteArray()).at("/data/downloadUrl").asText();
            var redirect=mvc.perform(get(URI.create(downloadUrl))).andExpect(status().isFound()).andReturn().getResponse();
            var pageDownload=HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(redirect.getHeader("Location"))).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(pageDownload.statusCode()).isEqualTo(200);
            assertThat(pageDownload.body()).isEqualTo(fromManifest).isEqualTo(verifiedContent);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void cleanupCredentialProbeLeavesExistingObjectsAndUploadsAlone(boolean versioned) throws Exception {
        String bucket="grant-"+UUID.randomUUID();
        try (var client=S3Client.builder().endpointOverride(URI.create(endpoint())).forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test","test"))).region(Region.US_EAST_1).build()) {
            client.createBucket(r->r.bucket(bucket));
            if (versioned) client.putBucketVersioning(r->r.bucket(bucket).versioningConfiguration(v->v.status("Enabled")));
            else reserve(client,bucket);
            jdbc.update("UPDATE tb_aws_storage_config SET endpoint=?,bucket=?,verified_account_id='000000000000',path_style_access=true,access_key_ciphertext=?,secret_key_ciphertext=? WHERE id=?",
                    endpoint(),bucket,cipher.encrypt("test"),cipher.encrypt("test"),config);
            var project=created();
            String prefix=projects.selectById(project.get("id").asLong()).getRootPrefix()+"/objects/2026/01/";
            String content=prefix+"existing";
            var saved=client.putObject(r->r.bucket(bucket).key(content),software.amazon.awssdk.core.sync.RequestBody.fromString("preserve"));
            String remote=client.createMultipartUpload(r->r.bucket(bucket).key(prefix+"neighbor")).uploadId();
            jdbc.update("""
                    INSERT INTO tb_file_object(project_id,folder_id,storage_config_id,display_name,object_key,origin,size_bytes,sha256,status,created_by,updated_by)
                    VALUES (?,?,?,'file',?,'S3',8,REPEAT('a',64),'AVAILABLE','actor','actor')
                    """,project.get("id").asLong(),project.get("rootFolderId").asLong(),config,content);
            long file=jdbc.queryForObject("SELECT id FROM tb_file_object WHERE project_id=?",Long.class,project.get("id").asLong());
            configs.captureCleanupRoute(config);
            jdbc.update("""
                    INSERT INTO tb_file_publication_location(file_id,storage_config_id,operation_hash,physical_key,physical_etag,read_key,read_version,read_etag,
                        purpose,status,cleanup_scope,cleanup_route_generation,cleanup_route_digest)
                    SELECT ?,?,REPEAT('b',64),?,?,?,?,?,'UPLOAD','READY','FILE_CONTENT',route_generation,route_digest
                    FROM tb_file_cleanup_route WHERE storage_config_id=? AND route_generation=?
                    """,file,config,content,saved.eTag(),content,saved.versionId(),saved.eTag(),config,configs.capturedGeneration(config));
            var service=application.getAutowireCapableBeanFactory().createBean(com.ruoyi.aws.service.AwsStorageConfigService.class);
            doReturn("000000000000").when(clientFactory).accountId(any(),any());
            var dropped=new java.util.concurrent.atomic.AtomicBoolean();
            var copiedKey=new java.util.concurrent.atomic.AtomicReference<String>();
            doAnswer(call->{
                S3Client actual=(S3Client)call.callRealMethod();
                S3Client wrapped=mock(S3Client.class,org.mockito.AdditionalAnswers.delegatesTo(actual));
                doAnswer(put->{
                    var request=put.<software.amazon.awssdk.services.s3.model.PutObjectRequest>getArgument(0);
                    var committed=actual.putObject(request,put.<software.amazon.awssdk.core.sync.RequestBody>getArgument(1));
                    if (request.key().startsWith(prefix) && request.metadata().containsKey("cleanup-probe") && dropped.compareAndSet(false,true)) {
                        if (versioned) {
                            String backup=request.key()+".backup";
                            client.copyObject(r->r.sourceBucket(bucket).sourceKey(request.key()).destinationBucket(bucket).destinationKey(backup));
                            client.copyObject(r->r.sourceBucket(bucket).sourceKey(backup).destinationBucket(bucket).destinationKey(request.key()));
                            client.deleteObject(r->r.bucket(bucket).key(request.key()).versionId(committed.versionId()));
                            copiedKey.set(request.key());
                        }
                        throw software.amazon.awssdk.core.exception.SdkClientException.create("lost committed probe response",new java.net.SocketTimeoutException());
                    }
                    return committed;
                }).when(wrapped).putObject(any(software.amazon.awssdk.services.s3.model.PutObjectRequest.class),any(software.amazon.awssdk.core.sync.RequestBody.class));
                return wrapped;
            }).when(clientFactory).create(any());
            var req=new com.ruoyi.aws.dto.StorageConfigRequest();
            req.bucket=bucket; req.name=configs.selectById(config).getName(); req.region="us-east-1";
            req.status=com.ruoyi.aws.domain.AwsValues.EnabledStatus.ENABLED; req.accessKey="test"; req.secretKey="test"; req.verifyCleanupAccess=true;
            var security=org.springframework.security.core.context.SecurityContextHolder.getContext();
            security.setAuthentication(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                    new com.ruoyi.auth.security.LoginUser(user,"operator",Set.of()),null,List.of()));
            try {
                for (int attempt=0;attempt<9;attempt++) {
                    try { service.update(config,req); break; }
                    catch (com.ruoyi.aws.service.StorageFailure pending) {
                        if (!pending.getMessage().contains("in progress") && !(dropped.get() && pending.status().value()==503)) throw pending;
                        jdbc.update("UPDATE tb_aws_storage_config SET probe_cleanup=JSON_SET(probe_cleanup,'$.expiresAt',0,'$.reconcileUntil',0) WHERE id=?",config);
                    }
                }
            } finally { org.springframework.security.core.context.SecurityContextHolder.clearContext(); }
            assertThat(dropped).isTrue();
            assertThat(jdbc.queryForObject("SELECT cleanup_replacement_verified_at FROM tb_file_publication_location WHERE file_id=?",java.sql.Timestamp.class,file)).isNotNull();
            assertThat(client.listMultipartUploads(r->r.bucket(bucket)).uploads()).extracting(u->u.uploadId()).containsExactly(remote);
            var inventory=client.listObjectVersions(r->r.bucket(bucket));
            if (versioned) {
                assertThat(inventory.versions()).extracting(v->v.key()).containsExactlyInAnyOrder(content,copiedKey.get(),copiedKey.get()+".backup");
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_storage_probe_review WHERE storage_config_id=?",Integer.class,config)).isOne();
            } else assertThat(inventory.versions()).extracting(v->v.key()).containsExactly(content);
            assertThat(inventory.deleteMarkers()).isEmpty();
            assertThat(client.getObjectAsBytes(r->r.bucket(bucket).key(content)).asUtf8String()).isEqualTo("preserve");
        }
    }

    @Test void failedUploadCleanupRemovesTheOwnedNoncurrentVersionAndPreservesReplacement() {
        String bucket="versioned-"+UUID.randomUUID(), key="merchant/a/project/b/objects/one";
        try (var client=S3Client.builder().endpointOverride(URI.create(endpoint())).forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test","test")))
                .region(Region.US_EAST_1).build()) {
            client.createBucket(r->r.bucket(bucket));
            client.putBucketVersioning(r->r.bucket(bucket).versioningConfiguration(v->v.status("Enabled")));
            var body=software.amazon.awssdk.core.sync.RequestBody.fromString("fixture");
            var original=client.putObject(r->r.bucket(bucket).key(key).metadata(Map.of("upload-session","original")),body);
            var lost=client.putObject(r->r.bucket(bucket).key(key).metadata(Map.of("upload-session","lost")),body);
            String backup=key+".restore";
            client.copyObject(r->r.sourceBucket(bucket).sourceKey(key).destinationBucket(bucket).destinationKey(backup));
            var copied=client.copyObject(r->r.sourceBucket(bucket).sourceKey(backup).destinationBucket(bucket).destinationKey(key));
            var replacement=client.putObject(r->r.bucket(bucket).key(key).metadata(Map.of("upload-session","replacement")),body);
            var c=new com.ruoyi.aws.domain.AwsStorageConfig();
            c.setBucket(bucket); c.setRegion("us-east-1"); c.setPathStyleAccess(true); c.setEndpoint(endpoint());
            c.setAccessKeyCiphertext(cipher.encrypt("test")); c.setSecretKeyCiphertext(cipher.encrypt("test"));
            var f=new com.ruoyi.aws.domain.FileObject(); f.setObjectKey(key); f.setSizeBytes(7L);
            var evidence=gateway.inspectMigrationCopy(c,f,copied.versionId(),copied.copyObjectResult().eTag());
            assertThat(evidence.versioned()).isTrue();
            org.assertj.core.api.Assertions.assertThatThrownBy(()->gateway.inspectMigrationCopy(c,f,null,copied.copyObjectResult().eTag()))
                    .isInstanceOf(com.ruoyi.aws.storage.S3ObjectGateway.IntegrityFailure.class);
            gateway.cleanup(c,f,"original",null,original.versionId());
            // A crash between CompleteMultipartUpload and pinning its returned version loses only the receipt.
            org.assertj.core.api.Assertions.assertThatThrownBy(()->gateway.cleanup(c,f,"lost",null,null))
                    .isInstanceOf(RuntimeException.class);
            assertThat(client.listObjectVersions(r->r.bucket(bucket).prefix(key)).versions())
                    .filteredOn(v->key.equals(v.key())).extracting(v->v.versionId())
                    .containsExactlyInAnyOrder(replacement.versionId(),copied.versionId(),lost.versionId());
            org.assertj.core.api.Assertions.assertThatThrownBy(()->gateway.complete(c,f,"lost-receipt",
                    List.of(new com.ruoyi.aws.dto.UploadCompleteRequest.Part(1,"tag")),16))
                    .isInstanceOf(RuntimeException.class);
        }
    }

    private void retireUninstalledCopies(S3Client client,String original,com.ruoyi.aws.domain.FileObject file,long task,long destination,String scenario) throws Exception {
        var project=file.getProjectId();
        assertThat(configs.selectById(destination).getFirstBoundAt()).isNull();
        assertThat(client.listObjectsV2(r->r.bucket(original)).contents()).hasSize(2);
        assertThat(tasks.releaseStorageMigration(task,1,"service:copy",com.ruoyi.aws.domain.AwsValues.TaskStatus.RETRY,java.time.Instant.now(),"stop copy")).isOne();
        edit(project,Map.of("projectName","App","status","DISABLED")).andExpect(status().isOk());
        if (scenario.endsWith("collector")) {
            String constraint="reject_retirement_"+task;
            jdbc.execute("ALTER TABLE tb_file_publication_location ADD CONSTRAINT "+constraint+" CHECK (owner_task_id<>"+task+" OR purpose<>'MIGRATION' OR status<>'RETIRED')");
            try {
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tasks.retireObsoleteMigration(task,2,"service:copy","service:retire"))
                        .isInstanceOf(org.springframework.dao.DataAccessException.class);
                assertThat(tasks.selectById(task).getStatus().name()).isEqualTo("RETRY");
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_publication_location WHERE owner_task_id=? AND status='READY'",Integer.class,task))
                        .isEqualTo(2);
            } finally { jdbc.execute("ALTER TABLE tb_file_publication_location DROP CHECK "+constraint); }
        }
        if (scenario.endsWith("batch")) assertThat(tasks.retireObsoleteMigrationBatch(100,"service:retire")).isPositive();
        else assertThat(tasks.retireObsoleteMigration(task,2,"service:copy","service:retire")).isOne();
        edit(project,Map.of("projectName","App","status","ENABLED")).andExpect(status().isOk());
        if (scenario.endsWith("collector") || scenario.endsWith("batch")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_publication_location WHERE owner_task_id=? AND status='RETIRED' AND next_retry_at<=CURRENT_TIMESTAMP(6)",Integer.class,task))
                    .isEqualTo(2);
            ReflectionTestUtils.invokeMethod(locations,"collectSuperseded",gateway);
            assertThat(files.selectById(file.getId()).getStatus().name()).isEqualTo("AVAILABLE");
            assertThat(client.listObjectsV2(r->r.bucket(original)).contents()).isEmpty();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_publication_location WHERE owner_task_id=? AND status='CLEANED' AND next_retry_at IS NULL",Integer.class,task)).isEqualTo(2);
            assertThat(configs.selectVisible(destination,user,true).isCleanupReferenced()).isFalse();
            clearInvocations(gateway);
            ReflectionTestUtils.invokeMethod(locations,"collectSuperseded",gateway);
            verify(gateway,never()).removeControlled(argThat(c->c!=null && c.getId()==destination),any());
            var freed=configs.selectById(destination);
            freed.setSecretKeyCiphertext(cipher.encrypt("rotated-after-collection"));
            assertThat(configs.update(freed)).isOne();
            return;
        }
        String replacement="replacement-"+UUID.randomUUID();
        client.createBucket(r->r.bucket(replacement));
        reserve(client,replacement);
        client.putObject(r->r.bucket(replacement).key("unrelated"),software.amazon.awssdk.core.sync.RequestBody.fromString("keep"));
        if (scenario.endsWith("freeze")) {
            var route=configs.selectById(destination);
            route.setBucket(replacement);
            assertThat(configs.update(route)).isZero();
            route=configs.selectById(destination);
            route.setSecretKeyCiphertext(cipher.encrypt("another-secret"));
            assertThat(configs.update(route)).isZero();
        } else if (scenario.endsWith("shared-account")) {
            var originalCredentials=configs.selectById(destination).getSecretKeyCiphertext();
            jdbc.update("UPDATE tb_aws_storage_config SET secret_key_ciphertext=?,config_version=config_version+1 WHERE id=?",
                    cipher.encrypt("a-different-project-only"),destination);
            doAnswer(call->{
                var route=call.<com.ruoyi.aws.domain.AwsStorageConfig>getArgument(0);
                if (!originalCredentials.equals(route.getSecretKeyCiphertext())) throw software.amazon.awssdk.services.s3.model.S3Exception.builder().statusCode(403).build();
                return call.callRealMethod();
            }).when(gateway).removeControlled(argThat(c->c!=null && c.getId()==destination),any());
        } else {
            // Simulate a database restore or out-of-band route drift beyond the normal update guard.
            assertThat(jdbc.update("UPDATE tb_aws_storage_config SET bucket=?,config_version=config_version+1 WHERE id=?",replacement,destination)).isOne();
        }
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/aws/files/"+file.getId())
                .header("Authorization",token).header("Idempotency-Key","retire")).andExpect(status().isNoContent());
        long batch=files.selectById(file.getId()).getRecycleBatchId();
        assertThat(files.beginPurge(project,file.getId(),batch,java.time.Instant.now().plus(40,java.time.temporal.ChronoUnit.DAYS),"service:purge")).isOne();
        gateway.purgePublished(file.getId(),batch,"service:purge");
        assertThat(files.selectById(file.getId()).getStatus().name()).isEqualTo("DELETED");
        assertThat(client.listObjectsV2(r->r.bucket(original)).contents()).isEmpty();
        assertThat(client.listObjectsV2(r->r.bucket(replacement)).contents()).extracting(v->v.key()).containsExactly("unrelated");
    }

    private void verifyVersionCleanupAuthority(S3Client client,String bucket,com.ruoyi.aws.domain.FileObject file,
            long task,long destination,byte[] content,String scenario) throws Exception {
        String worker="service:copy",key=file.readKey();
        long project=file.getProjectId(),id=file.getId();
        var first=client.putObject(r->r.bucket(bucket).key(key),software.amazon.awssdk.core.sync.RequestBody.fromBytes(content));
        byte[] bytes=scenario.endsWith("-rejected") ? "unrelated".getBytes(java.nio.charset.StandardCharsets.UTF_8) : content;
        var supplied=client.putObject(r->r.bucket(bucket).key(key),software.amazon.awssdk.core.sync.RequestBody.fromBytes(bytes));
        boolean managed=scenario.endsWith("-managed");
        String managedKey=null,managedVersion=null;
        if (scenario.endsWith("-rejected")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(()->migrationCopies.record(task,1,worker,id,key,supplied.versionId(),supplied.eTag()))
                    .isInstanceOf(com.ruoyi.aws.storage.S3ObjectGateway.IntegrityFailure.class);
            assertThat(tasks.verifyStorageMigration(task,1,worker)).isZero();
            assertThat(projects.completeMigration(project,config,destination,0,task,1,worker)).isZero();
            assertThat(tasks.releaseStorageMigration(task,1,worker,com.ruoyi.aws.domain.AwsValues.TaskStatus.RETRY,java.time.Instant.now(),"rejected target")).isOne();
            edit(project,Map.of("projectName","App","status","DISABLED")).andExpect(status().isOk());
            assertThat(tasks.retireObsoleteMigration(task,2,worker,"service:retire")).isOne();
            assertThat(json.readTree(tasks.selectById(task).getResult()).path("outcome").asText()).isEqualTo("CANCELLED");
            edit(project,Map.of("projectName","App","status","ENABLED")).andExpect(status().isOk());
        } else {
            if (managed) migrationCopies.copy(task,1,worker,id);
            else if (scenario.endsWith("-compat"))
                assertThat(tasks.recordMigrationFileVersion(task,1,worker,id,file.getObjectVersionId(),supplied.versionId(),supplied.eTag(),true)).isOne();
            else migrationCopies.record(task,1,worker,id,key,supplied.versionId(),supplied.eTag());
            assertThat(tasks.verifyStorageMigration(task,1,worker)).isOne();
            assertThat(projects.completeMigration(project,config,destination,0,task,1,worker)).isPositive();
            assertThat(tasks.finishStorageMigration(task,1,worker)).isOne();
            var migrated=files.selectById(id);
            assertThat(download(gateway.signPublishedGet(configs.selectById(destination),migrated,java.time.Duration.ofMinutes(1)))).isEqualTo(content);
            if (managed) {
                managedKey=migrated.readKey();
                managedVersion=migrated.getObjectVersionId();
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_publication_location WHERE owner_task_id=? AND purpose='STAGE' AND status='READY' AND response_recorded_at IS NOT NULL AND BINARY read_key=BINARY ? AND BINARY read_version=BINARY ?",
                        Integer.class,task,managedKey,managedVersion)).isOne();
            }
        }
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/aws/files/"+id)
                .header("Authorization",token).header("Idempotency-Key","retire")).andExpect(status().isNoContent());
        long batch=files.selectById(id).getRecycleBatchId();
        assertThat(files.beginPurge(project,id,batch,java.time.Instant.now().plus(40,java.time.temporal.ChronoUnit.DAYS),"service:purge")).isOne();
        gateway.purgePublished(id,batch,"service:purge");
        assertThat(files.selectById(id).getStatus().name()).isEqualTo("DELETED");
        assertThat(client.listObjectVersions(r->r.bucket(bucket).prefix(key)).versions()).extracting(v->v.versionId())
                .containsExactlyInAnyOrder(first.versionId(),supplied.versionId());
        assertThat(client.getObjectAsBytes(r->r.bucket(bucket).key(key).versionId(supplied.versionId())).asByteArray()).isEqualTo(bytes);
        if (managed) {
            String address=managedKey;
            assertThat(client.listObjectVersions(r->r.bucket(bucket).prefix(address)).versions()).isEmpty();
        }
        if (scenario.endsWith("-rejected"))
            assertThat(jdbc.queryForObject("SELECT status FROM tb_file_publication_location WHERE owner_task_id=? AND purpose='MIGRATION'",
                    String.class,task)).isEqualTo("REVIEW");
    }

    private void rejectDeletedTargetVersion(S3Client client,String bucket,com.ruoyi.aws.domain.FileObject file,
            long task,long destination,byte[] content,boolean compatibility) {
        String key=file.readKey(),worker="service:copy";
        var body=software.amazon.awssdk.core.sync.RequestBody.fromBytes(content);
        var receipt=client.putObject(r->r.bucket(bucket).key(key),body);
        var successor=client.putObject(r->r.bucket(bucket).key(key),body);
        String version=receipt.versionId(),etag=receipt.eTag();
        Runnable record=()->migrationCopies.record(task,1,worker,file.getId(),key,version,etag);
        Runnable removeAndReplay=()->{
            client.deleteObject(r->r.bucket(bucket).key(key).versionId(version));
            org.assertj.core.api.Assertions.assertThatThrownBy(record::run)
                    .isInstanceOf(com.ruoyi.aws.storage.S3ObjectGateway.IntegrityFailure.class);
        };
        if (compatibility) {
            assertThat(tasks.recordMigrationFileVersion(task,1,worker,file.getId(),file.getObjectVersionId(),version,etag,true)).isOne();
            assertThat(tasks.verifyStorageMigration(task,1,worker)).isOne();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_publication_location WHERE owner_task_id=?",Integer.class,task)).isZero();
            org.assertj.core.api.Assertions.assertThatThrownBy(()->migrationCopies.record(task,1,worker,file.getId(),key,UUID.randomUUID().toString(),etag))
                    .isInstanceOf(com.ruoyi.aws.storage.S3ObjectGateway.IntegrityFailure.class);
            assertThat(jdbc.queryForObject("SELECT result->>'$.verified' FROM tb_file_operation_task WHERE id=?",String.class,task)).isEqualTo("true");
            removeAndReplay.run();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_publication_location WHERE owner_task_id=? AND purpose='MIGRATION' AND BINARY physical_version=BINARY ? AND status='REVIEW'",
                    Integer.class,task,version)).isOne();
            assertThat(jdbc.queryForObject("SELECT invalidated_at IS NOT NULL FROM tb_file_migration_version WHERE task_id=? AND read_nonce IS NULL AND stage_nonce IS NULL",
                    Boolean.class,task)).isTrue();
            assertThat(jdbc.queryForObject("SELECT COALESCE(result->>'$.verified','false') FROM tb_file_operation_task WHERE id=?",String.class,task)).isEqualTo("false");
        } else {
            doAnswer(call->{
                call.callRealMethod();
                assertThat(jdbc.queryForObject("SELECT status FROM tb_file_publication_location WHERE owner_task_id=? AND purpose='MIGRATION'",String.class,task))
                        .isEqualTo("PLANNED");
                removeAndReplay.run();
                return null;
            }).when(gateway).verifyBrowserPublication(any(),any(),any());
            org.assertj.core.api.Assertions.assertThatThrownBy(record::run).isInstanceOf(com.ruoyi.aws.service.StorageFailure.class);
            assertThat(jdbc.queryForObject("SELECT status FROM tb_file_publication_location WHERE owner_task_id=? AND purpose='MIGRATION'",String.class,task))
                    .isEqualTo("REVIEW");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_migration_version WHERE task_id=?",Integer.class,task)).isZero();
        }
        assertThat(tasks.verifyStorageMigration(task,1,worker)).isZero();
        if (compatibility) {
            // The durable mapping also vetoes cutover independently of a stale cached verification marker.
            jdbc.update("UPDATE tb_file_operation_task SET result=JSON_SET(result,'$.verified',CAST('true' AS JSON),'$.verifiedClaimVersion',1,'$.versionPinsVerified',1) WHERE id=?",task);
        }
        assertThat(projects.completeMigration(file.getProjectId(),config,destination,0,task,1,worker)).isZero();
        assertThat(client.headObject(r->r.bucket(bucket).key(key)).versionId()).isEqualTo(successor.versionId());
    }

    @Test void enablingVersioningAfterUploadPreservesTheOriginalNullVersionAndNewCurrentVersion() {
        String bucket="transition-"+UUID.randomUUID(),key="old-key";
        try(var client=S3Client.builder().endpointOverride(URI.create(endpoint())).forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test","test")))
                .region(Region.US_EAST_1).build()) {
            client.createBucket(r->r.bucket(bucket));
            var body=software.amazon.awssdk.core.sync.RequestBody.fromString("same bytes");
            var raw=client.putObject(r->r.bucket(bucket).key(key),body);
            var c=configs.selectById(config);
            c.setBucket(bucket); c.setRegion("us-east-1"); c.setPathStyleAccess(true); c.setEndpoint(endpoint());
            c.setAccessKeyCiphertext(cipher.encrypt("test")); c.setSecretKeyCiphertext(cipher.encrypt("test"));
            client.putObject(r->r.bucket(bucket).key(key).metadata(Map.of("generation","replacement")),body);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->gateway.removePhysical(c,key,null,raw.eTag()))
                    .isInstanceOf(com.ruoyi.aws.storage.S3ObjectGateway.UnprovenVersion.class);
            client.putBucketVersioning(r->r.bucket(bucket).versioningConfiguration(v->v.status("Enabled")));
            var current=client.putObject(r->r.bucket(bucket).key(key),software.amazon.awssdk.core.sync.RequestBody.fromString("current"));
            org.assertj.core.api.Assertions.assertThatThrownBy(()->gateway.removePhysical(c,key,null,raw.eTag()))
                    .isInstanceOf(com.ruoyi.aws.storage.S3ObjectGateway.UnprovenVersion.class);
            var versions=client.listObjectVersions(r->r.bucket(bucket).prefix(key));
            assertThat(versions.versions()).extracting(v->v.versionId()).containsExactlyInAnyOrder("null",current.versionId());
            assertThat(versions.deleteMarkers()).isEmpty();
            assertThat(client.getObjectAsBytes(r->r.bucket(bucket).key(key)).asUtf8String()).isEqualTo("current");
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"ordinary","empty","staging-successor","missing-stage","replaced-read",
            "stage-reviewed-after-head","read-reviewed-after-head","read-reviewed-before-verify","read-reviewed-before-cutover","versioned-read-reviewed-before-cutover","stale-observation","versioned-planned-deletion","versioned-compat-deletion",
            "versioned-purge-rejected","versioned-purge-supplied","versioned-purge-compat","versioned-purge-managed",
            "retire-freeze","retire-purge-drift","retire-purge-shared-account","retire-collector","retire-batch"})
    void ordinaryBucketDownloadWorksWithOnlyTheRedirectLocation(String scenario) throws Exception {
        boolean empty=scenario.equals("empty");
        String bucket="ordinary-"+UUID.randomUUID(),key="merchant/a/project/b/objects/legacy-"+UUID.randomUUID();
        byte[] content=empty?new byte[0]:"legacy downloadable content".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try (var client=S3Client.builder().endpointOverride(URI.create(endpoint())).forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test","test")))
                .region(Region.US_EAST_1).build()) {
            client.createBucket(r->r.bucket(bucket));
            reserve(client,bucket);
            var source=client.putObject(r->r.bucket(bucket).key(key),software.amazon.awssdk.core.sync.RequestBody.fromBytes(content));
            var c=configs.selectById(config);
            c.setBucket(bucket); c.setRegion("us-east-1"); c.setPathStyleAccess(true); c.setEndpoint(endpoint());
            c.setAccessKeyCiphertext(cipher.encrypt("test")); c.setSecretKeyCiphertext(cipher.encrypt("test"));
            jdbc.update("UPDATE tb_aws_storage_config SET endpoint=?,bucket=?,access_key_ciphertext=?,secret_key_ciphertext=?,path_style_access=true WHERE id=?",
                    endpoint(),bucket,cipher.encrypt("test"),cipher.encrypt("test"),config);
            c.setVerifiedAccountId("000000000000");
            jdbc.update("UPDATE tb_aws_storage_config SET verified_account_id='000000000000' WHERE id=?",config);
            var project=created();
            var f=new com.ruoyi.aws.domain.FileObject(); f.setStorageConfigId(config); f.setProjectId(project.get("id").asLong());
            f.setFolderId(project.get("rootFolderId").asLong()); f.setDisplayName("legacy.bin"); f.setCreatedBy("legacy");
            f.setObjectKey(key); f.setEtag(source.eTag()); f.setSizeBytes((long)content.length);
            f.setSha256(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)));
            f.setStatus(com.ruoyi.aws.domain.AwsValues.FileStatus.AVAILABLE); f.setOrigin(com.ruoyi.aws.domain.AwsValues.FileOrigin.S3);
            assertThat(files.insert(f)).isOne();
            assertThat(gateway.inspectMigrationCopy(c,f,null,source.eTag()).versioned()).isFalse();
            doAnswer(call->{
                assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
                        .as("legacy publication HEAD releases database locks").isFalse();
                throw software.amazon.awssdk.core.exception.SdkClientException.create("post-write HEAD timeout");
            }).doCallRealMethod().when(gateway).verifySnapshot(any(),any(),any(),anyString());
            org.assertj.core.api.Assertions.assertThatThrownBy(()->gateway.signPublishedGet(c,f,java.time.Duration.ofMinutes(1)))
                    .isInstanceOf(software.amazon.awssdk.core.exception.SdkClientException.class);
            assertThat(jdbc.queryForObject("SELECT read_etag FROM tb_file_publication_location WHERE file_id=?",String.class,f.getId()))
                    .as("write receipt survives post-response HEAD timeout").isNotBlank();
            String constraint="lost_snapshot_install_"+f.getId();
            jdbc.execute("ALTER TABLE tb_file_object ADD CONSTRAINT "+constraint
                    +" CHECK (object_key<>'"+key+"' OR published_object_key IS NULL)");
            try {
                org.assertj.core.api.Assertions.assertThatThrownBy(()->gateway.signPublishedGet(c,f,java.time.Duration.ofMinutes(1)))
                        .isInstanceOf(org.springframework.dao.DataAccessException.class);
            } finally {jdbc.execute("ALTER TABLE tb_file_object DROP CHECK "+constraint);}
            assertThat(files.selectById(f.getId()).getPublishedObjectKey()).isNull();
            assertThat(jdbc.queryForObject("SELECT read_etag FROM tb_file_publication_location WHERE file_id=? AND purpose='LEGACY'",
                    String.class,f.getId())).as("provider response committed independently of installation").isNotBlank();
            assertThat(jdbc.queryForObject("SELECT status FROM tb_file_publication_location WHERE file_id=? AND purpose='LEGACY'",
                    String.class,f.getId())).isEqualTo("PLANNED");
            String other="destination-"+UUID.randomUUID();
            var targetId=newConfig();
            client.createBucket(r->r.bucket(other));
            if (scenario.startsWith("versioned-")) client.putBucketVersioning(r->r.bucket(other).versioningConfiguration(
                    v->v.status(software.amazon.awssdk.services.s3.model.BucketVersioningStatus.ENABLED)));
            if (!scenario.startsWith("versioned-")) reserve(client,other);
            jdbc.update("UPDATE tb_aws_storage_config SET verified_account_id='000000000000' WHERE id=?",targetId);
            jdbc.update("UPDATE tb_aws_storage_config SET endpoint=?,bucket=?,access_key_ciphertext=?,secret_key_ciphertext=?,path_style_access=true WHERE id=?",
                    endpoint(),other,cipher.encrypt("test"),cipher.encrypt("test"),targetId);
            long projectId=f.getProjectId();
            var task=new com.ruoyi.aws.domain.FileOperationTask(); task.setProjectId(projectId);task.setMerchantNo(merchant);
            task.setTaskType("STORAGE_MIGRATE");task.setOperation("migration");task.setSubjectId("service:copy");
            task.setKeyHash("a".repeat(64));task.setPayloadHash("b".repeat(64));task.setCreatedBy("service:copy");
            task.setStatus(com.ruoyi.aws.domain.AwsValues.TaskStatus.PENDING);
            task.setPayload(json.writeValueAsString(Map.of("sourceConfigId",config,"targetConfigId",targetId,"bindingVersion",0)));
            assertThat(tasks.insert(task)).isOne();
            var now=java.time.Instant.now();
            assertThat(tasks.claim(task.getId(),0,now,now.plusSeconds(90),"service:copy")).isZero();
            assertThat(tasks.retireObsoleteMigration(task.getId(),0,"service:copy","service:retire")).isZero();
            // Recovery still owns the exact destination even if the original key changes before the DB install.
            client.putObject(r->r.bucket(bucket).key(key),software.amazon.awssdk.core.sync.RequestBody.fromString("new content"));
            ReflectionTestUtils.invokeMethod(locations,"recoverLegacy",gateway);
            var link=gateway.signPublishedGet(c,files.selectById(f.getId()),java.time.Duration.ofMinutes(1));
            assertThat(link.isBrowserExecutable()).isTrue();
            assertThat(files.selectById(f.getId()).getPublishedObjectKey()).as("legacy read must install its physical locator").isNotBlank();
            client.putObject(r->r.bucket(bucket).key(key),software.amazon.awssdk.core.sync.RequestBody.fromString("new content"));
            var get=HttpRequest.newBuilder(URI.create(link.url())).GET().build();
            assertThat(HttpClient.newHttpClient().send(get,HttpResponse.BodyHandlers.ofByteArray()).body()).isEqualTo(content);
            var installed=files.selectById(f.getId());
            assertThat(download(gateway.signPublishedGet(c,installed,java.time.Duration.ofMinutes(1)))).isEqualTo(content);
            assertThat(tasks.claim(task.getId(),0,now,now.plusSeconds(90),"service:copy")).isOne();
            if (scenario.startsWith("versioned-purge-")) {
                verifyVersionCleanupAuthority(client,other,installed,task.getId(),targetId,content,scenario);
                return;
            }
            if (scenario.endsWith("-deletion")) {
                rejectDeletedTargetVersion(client,other,installed,task.getId(),targetId,content,scenario.equals("versioned-compat-deletion"));
                return;
            }
            doThrow(software.amazon.awssdk.core.exception.SdkClientException.create("staging HEAD timeout"))
                    .doCallRealMethod().when(gateway).verifySnapshot(argThat(target->target!=null && targetId==target.getId()),
                            any(),argThat(address->address!=null && address.key().contains("/objects/migrations/")),anyString());
            org.assertj.core.api.Assertions.assertThatThrownBy(()->migrationCopies.copy(task.getId(),1,"service:copy",f.getId()))
                    .isInstanceOf(software.amazon.awssdk.core.exception.SdkClientException.class);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_migration_version WHERE task_id=?",Integer.class,task.getId())).isZero();
            var staging=jdbc.queryForMap("""
                    SELECT read_key,write_nonce,read_etag,response_generation,source_storage_config_id FROM tb_file_publication_location
                    WHERE file_id=? AND storage_config_id=? AND purpose='STAGE' AND response_recorded_at IS NOT NULL
                    """,f.getId(),targetId);
            assertThat(((Number)staging.get("source_storage_config_id")).longValue()).isEqualTo(config);
            assertThat(((Number)staging.get("response_generation")).longValue()).isEqualTo(1);
            if (scenario.endsWith("-after-head")) {
                String purpose=scenario.startsWith("stage-")?"STAGE":"MIGRATION";
                doAnswer(call->{
                    call.callRealMethod();
                    assertThat(jdbc.update("UPDATE tb_file_publication_location SET status='REVIEW' WHERE owner_task_id=? AND purpose=?",
                            task.getId(),purpose)).isOne();
                    return null;
                }).when(gateway).verifyBrowserPublication(any(),any(),any());
                org.assertj.core.api.Assertions.assertThatThrownBy(()->migrationCopies.copy(task.getId(),1,"service:copy",f.getId()))
                        .isInstanceOf(com.ruoyi.aws.service.StorageFailure.class);
                assertThat(jdbc.queryForObject("SELECT status FROM tb_file_publication_location WHERE owner_task_id=? AND purpose=?",
                        String.class,task.getId(),purpose)).isEqualTo("REVIEW");
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_migration_version WHERE task_id=?",Integer.class,task.getId())).isZero();
                return;
            }
            migrationCopies.copy(task.getId(),1,"service:copy",f.getId());
            var mapping=jdbc.queryForMap("SELECT stage_nonce,read_nonce,target_physical_key,target_physical_etag FROM tb_file_migration_version WHERE task_id=?",task.getId());
            assertThat(mapping).containsEntry("stage_nonce",staging.get("write_nonce"))
                    .containsEntry("read_nonce",jdbc.queryForObject("SELECT write_nonce FROM tb_file_publication_location WHERE owner_task_id=? AND purpose='MIGRATION'",String.class,task.getId()))
                    .containsEntry("target_physical_key",staging.get("read_key")).containsEntry("target_physical_etag",staging.get("read_etag"));
            if (scenario.startsWith("retire-")) {
                retireUninstalledCopies(client,other,installed,task.getId(),targetId,scenario);
                return;
            }
            if (scenario.equals("stale-observation")) {
                var takeover=new java.util.concurrent.atomic.AtomicBoolean(true);
                doAnswer(call->{
                    if (!takeover.getAndSet(false)) return call.callRealMethod();
                    var retryAt=java.time.Instant.now();
                    assertThat(tasks.releaseStorageMigration(task.getId(),1,"service:copy",com.ruoyi.aws.domain.AwsValues.TaskStatus.RETRY,
                            retryAt,"handoff")).isOne();
                    assertThat(tasks.claim(task.getId(),2,retryAt.plusSeconds(1),retryAt.plusSeconds(90),"service:next")).isOne();
                    migrationCopies.copy(task.getId(),3,"service:next",f.getId());
                    throw new com.ruoyi.aws.storage.S3ObjectGateway.UnprovenVersion();
                }).when(gateway).verifySnapshot(argThat(target->target!=null && targetId==target.getId()),any(),
                        argThat(address->address!=null && address.key().contains("/objects/migrations/")),anyString());
                org.assertj.core.api.Assertions.assertThatThrownBy(()->migrationCopies.copy(task.getId(),1,"service:copy",f.getId()))
                        .isInstanceOf(com.ruoyi.aws.storage.S3ObjectGateway.UnprovenVersion.class);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_publication_location WHERE owner_task_id=? AND owner_generation=3 AND status='READY'",
                        Integer.class,task.getId())).isEqualTo(2);
                assertThat(tasks.verifyStorageMigration(task.getId(),3,"service:next")).isOne();
                return;
            }
            if (scenario.equals("missing-stage") || scenario.equals("replaced-read")) {
                String purpose=scenario.equals("missing-stage")?"STAGE":"MIGRATION";
                String address=jdbc.queryForObject("SELECT read_key FROM tb_file_publication_location WHERE owner_task_id=? AND purpose=?",String.class,task.getId(),purpose);
                assertThat(tasks.verifyStorageMigration(task.getId(),1,"service:copy")).isOne();
                if (purpose.equals("STAGE")) client.deleteObject(r->r.bucket(other).key(address));
                else client.putObject(r->r.bucket(other).key(address),software.amazon.awssdk.core.sync.RequestBody.fromString("successor"));
                org.assertj.core.api.Assertions.assertThatThrownBy(()->migrationCopies.copy(task.getId(),1,"service:copy",f.getId()))
                        .isInstanceOf(com.ruoyi.aws.storage.S3ObjectGateway.UnprovenVersion.class);
                assertThat(jdbc.queryForObject("SELECT status FROM tb_file_publication_location WHERE owner_task_id=? AND purpose=?",
                        String.class,task.getId(),purpose)).isEqualTo("REVIEW");
                assertThat(jdbc.queryForObject("SELECT invalidated_at IS NOT NULL FROM tb_file_migration_version WHERE task_id=?",Boolean.class,task.getId())).isTrue();
                assertThat(tasks.verifyStorageMigration(task.getId(),1,"service:copy")).isZero();
                assertThat(projects.completeMigration(projectId,config,targetId,0,task.getId(),1,"service:copy")).isZero();
                if (purpose.equals("MIGRATION")) assertThat(client.getObjectAsBytes(r->r.bucket(other).key(address)).asUtf8String()).isEqualTo("successor");
                return;
            }
            if (scenario.contains("read-reviewed-before-")) {
                if (scenario.endsWith("cutover")) assertThat(tasks.verifyStorageMigration(task.getId(),1,"service:copy")).isOne();
                assertThat(jdbc.update("UPDATE tb_file_publication_location SET status='REVIEW' WHERE owner_task_id=? AND purpose='MIGRATION'",task.getId())).isOne();
                if (scenario.endsWith("cutover")) assertThat(projects.completeMigration(projectId,config,targetId,0,task.getId(),1,"service:copy")).isZero();
                else assertThat(tasks.verifyStorageMigration(task.getId(),1,"service:copy")).isZero();
                assertThat(projects.selectById(projectId).getStorageConfigId()).isEqualTo(config);
                return;
            }
            if (scenario.equals("ordinary")) {
                jdbc.update("UPDATE tb_file_publication_location SET status='REVIEW' WHERE write_nonce=?",staging.get("write_nonce"));
                assertThat(tasks.verifyStorageMigration(task.getId(),1,"service:copy")).isZero();
                jdbc.update("UPDATE tb_file_publication_location SET status='READY' WHERE write_nonce=?",staging.get("write_nonce"));
            }
            assertThat(tasks.verifyStorageMigration(task.getId(),1,"service:copy")).isOne();
            if (scenario.equals("ordinary")) {
                jdbc.update("UPDATE tb_file_publication_location SET status='REVIEW' WHERE write_nonce=?",staging.get("write_nonce"));
                assertThat(projects.completeMigration(projectId,config,targetId,0,task.getId(),1,"service:copy")).isZero();
                jdbc.update("UPDATE tb_file_publication_location SET status='READY' WHERE write_nonce=?",staging.get("write_nonce"));
            }
            assertThat(projects.completeMigration(projectId,config,targetId,0,task.getId(),1,"service:copy")).isPositive();
            assertThat(tasks.finishStorageMigration(task.getId(),1,"service:copy")).isOne();
            if (scenario.equals("ordinary")) ReflectionTestUtils.invokeMethod(locations,"collectSuperseded",gateway);
            var migrated=files.selectById(f.getId());
            assertThat(migrated.getPhysicalObjectKey()).isEqualTo(staging.get("read_key"));
            assertThat(migrated.getPublishedObjectKey()).isNotBlank().isNotEqualTo(migrated.getPhysicalObjectKey());
            assertThat(client.headObject(r->r.bucket(other).key(migrated.getPhysicalObjectKey())).metadata())
                    .containsEntry("publication-generation",staging.get("write_nonce").toString());
            assertThat(client.headObject(r->r.bucket(other).key(migrated.getPhysicalObjectKey())).contentLength()).isEqualTo(content.length);
            assertThat(download(gateway.signPublishedGet(configs.selectById(targetId),migrated,java.time.Duration.ofMinutes(1)))).isEqualTo(content);
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/aws/files/"+f.getId())
                    .header("Authorization",token).header("Idempotency-Key","retire")).andExpect(status().isNoContent());
            long recycleBatch=files.selectById(f.getId()).getRecycleBatchId();
            assertThat(files.beginPurge(projectId,f.getId(),recycleBatch,java.time.Instant.now().plus(40,java.time.temporal.ChronoUnit.DAYS),"service:purge")).isOne();
            if (scenario.equals("staging-successor")) {
                String address=migrated.getPhysicalObjectKey();
                client.copyObject(r->r.sourceBucket(other).sourceKey(address).destinationBucket(other).destinationKey("operator-copy"));
                client.copyObject(r->r.sourceBucket(other).sourceKey("operator-copy").destinationBucket(other).destinationKey(address));
                org.assertj.core.api.Assertions.assertThatThrownBy(()->gateway.purgePublished(f.getId(),recycleBatch,"service:purge"))
                        .isInstanceOf(com.ruoyi.aws.storage.S3ObjectGateway.UnprovenVersion.class);
                assertThat(client.getObjectAsBytes(r->r.bucket(other).key(address)).asByteArray()).isEqualTo(content);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_publication_location WHERE file_id=? AND status='REVIEW'",
                        Integer.class,f.getId())).isPositive();
            } else {
                gateway.purgePublished(f.getId(),recycleBatch,"service:purge");
                assertThat(files.selectById(f.getId()).getStatus().name()).isEqualTo("DELETED");
                assertThat(client.listObjectsV2(r->r.bucket(other)).contents()).isEmpty();
            }
            assertThat(client.listObjectsV2(r->r.bucket(bucket)).contents()).extracting(obj->obj.key()).containsExactly(key);
            assertThat(client.getObjectAsBytes(r->r.bucket(bucket).key(key)).asUtf8String()).isEqualTo("new content");
        }
    }

    private byte[] download(com.ruoyi.aws.storage.S3ObjectGateway.SignedGet signed) throws Exception {
        var response=HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(signed.url())).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(response.statusCode()).isEqualTo(200);
        return response.body();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"ordinary","versioned","copied-successor","small-json"})
    void browserStreamsTwoSignedPartsAndAbortReleasesSecondReservation(String scenario) throws Exception {
        boolean versioned=scenario.equals("versioned");
        String bucket = "upload-"+UUID.randomUUID();
        try (var s3 = S3Client.builder().endpointOverride(URI.create(endpoint())).forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test","test")))
                .region(Region.US_EAST_1).build()) {
            s3.createBucket(r->r.bucket(bucket));
            reserve(s3,bucket);
            jdbc.update("UPDATE tb_aws_storage_config SET verified_account_id='000000000000' WHERE id=?",config);
            if (versioned) s3.putBucketVersioning(r->r.bucket(bucket).versioningConfiguration(v->v.status("Enabled")));
            jdbc.update("UPDATE tb_aws_storage_config SET endpoint=?,bucket=?,access_key_ciphertext=?,secret_key_ciphertext=?,path_style_access=true WHERE id=?",
                    endpoint(),bucket,cipher.encrypt("test"),cipher.encrypt("test"),config);
            var project = created();
            int partSize = 16*1024*1024;
            Path first = temp.resolve("part-1"), second = temp.resolve("part-2");
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] block = new byte[8192];
            try (OutputStream os = Files.newOutputStream(first)) {
                for (int n=0; n<partSize; n+=block.length) { os.write(block); digest.update(block); }
            }
            Files.write(second,new byte[]{42}); digest.update((byte)42);
            boolean tiny=scenario.equals("small-json");
            if (tiny) {
                byte[] payload="{\"build\":7}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                Files.write(first,payload); digest.reset(); digest.update(payload);
            }
            long length=tiny?Files.size(first):partSize+1L;
            String sha = HexFormat.of().formatHex(digest.digest());
            var input = new HashMap<String,Object>(Map.of("projectId",project.get("id").longValue(),"folderId",project.get("rootFolderId").longValue(),
                    "sizeBytes",length,"displayName",tiny?"release.json":"release.zip","contentType",tiny?"application/json":"application/zip","sha256",sha));
            var session = postUpload("initiate",input,"start",201);
            assertThat(postUpload("initiate",input,"start",201)).isEqualTo(session);
            String upload = session.get("uploadId").asText();
            String objectKey = jdbc.queryForObject("SELECT object_key FROM tb_file_object WHERE id=?",String.class,session.get("fileId").longValue());
            assertThat(objectKey).endsWith("/objects/by-folder/"+input.get("displayName"));
            // A separate client can open a multipart upload against the same deterministic key.
            String foreignUpload = s3.createMultipartUpload(r->r.bucket(bucket).key(objectKey)).uploadId();
            assertThat(session.get("partSizeBytes").asInt()).isEqualTo(partSize);
            var parts = new ArrayList<Map<String,Object>>();
            HttpClient browser = HttpClient.newHttpClient();
            for (int i=1; i<=(tiny?1:2); i++) {
                String url = postUpload(upload+"/parts/sign",Map.of("partNumber",i),"unused",200).get("url").asText();
                assertThat(url).contains("X-Amz-Expires=900");
                var put = HttpRequest.newBuilder(URI.create(url)).PUT(HttpRequest.BodyPublishers.ofFile(i==1?first:second)).build();
                var reply = browser.send(put,HttpResponse.BodyHandlers.discarding());
                assertThat(reply.statusCode()).isEqualTo(200);
                parts.add(Map.of("partNumber",i,"etag",reply.headers().firstValue("ETag").orElseThrow()));
            }
            // LocalStack lacks Batch Operations. Its multipart HEAD alone must leave confirmation pending.
            var complete = Map.of("sha256",sha,"parts",parts);
            if (!versioned) doThrow(software.amazon.awssdk.core.exception.SdkClientException.create("native HEAD timeout"))
                    .doCallRealMethod().when(gateway).head(any(),argThat(f->f!=null && objectKey.equals(f.getObjectKey())),isNull());
            postUpload(upload+"/complete",complete,"finish",202);
            if (!versioned) {
                assertThat(jdbc.queryForObject("SELECT result->>'$.nativeResponse.key' FROM tb_file_operation_task WHERE id=?",String.class,upload)).isEqualTo(objectKey);
                jdbc.update("UPDATE tb_file_operation_task SET next_retry_at=CURRENT_TIMESTAMP(6) WHERE id=?",upload);
                ReflectionTestUtils.invokeMethod(uploads,"recover",Long.parseLong(upload));
            }
            postUpload(upload+"/complete",complete,"finish",202);
            var header = s3.headObject(r->r.bucket(bucket).key(objectKey));
            assertThat(header.contentLength()).isEqualTo(length);
            assertThat(header.metadata()).containsEntry("sha256",sha);
            // The emulator does not implement S3 Batch. Supply its report digest at that single boundary.
            when(batch.start(any(),any(),any(),anyString())).thenReturn("checksum-job");
            when(batch.poll(any(),any(),any(),anyString(),eq("checksum-job"))).thenReturn(sha);
            ReflectionTestUtils.invokeMethod(uploads,"recover",Long.parseLong(upload));
            if (!versioned) doThrow(software.amazon.awssdk.core.exception.SdkClientException.create("snapshot HEAD timed out after completion"))
                    .doCallRealMethod().when(gateway).verifySnapshot(any(),any(),any(),anyString());
            ReflectionTestUtils.invokeMethod(uploads,"recover",Long.parseLong(upload));
            if (!versioned) {
                String acknowledged=jdbc.queryForObject("SELECT read_key FROM tb_file_publication_location WHERE owner_task_id=? AND response_recorded_at IS NOT NULL",String.class,upload);
                jdbc.update("UPDATE tb_file_operation_task SET next_retry_at=CURRENT_TIMESTAMP(6) WHERE id=?",upload);
                ReflectionTestUtils.invokeMethod(uploads,"recover",Long.parseLong(upload));
                assertThat(files.selectById(session.get("fileId").asLong()).readKey()).isEqualTo(acknowledged);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_publication_location WHERE owner_task_id=?",Integer.class,upload)).isOne();
            }
            var published=postUpload(upload+"/complete",complete,"finish",200);
            assertThat(published.get("status").asText()).isEqualTo("AVAILABLE");
            if (versioned) assertThat(published.path("objectVersionId").asText()).isEqualTo(header.versionId()).isNotBlank();
            var row=files.selectById(published.get("id").asLong());
            if (!versioned) assertThat(row.getPublishedObjectKey()).contains(".file-center/published/").endsWith(sha);
            var storage=configs.selectById(config);
            if (versioned) {
                s3.putObject(r->r.bucket(bucket).key(objectKey),software.amazon.awssdk.core.sync.RequestBody.fromString("replacement"));
                s3.deleteObject(r->r.bucket(bucket).key(objectKey));
            }
            assertThat(gateway.headPublished(storage,row).length()).isEqualTo(length);
            var link=gateway.signPublishedGet(storage,row,java.time.Duration.ofMinutes(1));
            var detail=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/aws/files/"+row.getId())
                    .header("Authorization",token)).andExpect(status().isOk()).andReturn().getResponse();
            String gatewayUrl=json.readTree(detail.getContentAsByteArray()).at("/data/downloadUrl").asText();
            assertThat(gatewayUrl).startsWith("/api/aws/files/"+row.getId()+"/download?token=");
            var redirect=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(URI.create(gatewayUrl)))
                    .andExpect(status().isFound()).andReturn().getResponse();
            assertThat(redirect.getRedirectedUrl()).contains("X-Amz-Expires=").doesNotContain("X-Amz-SignedHeaders=host%3B");
            var get=HttpRequest.newBuilder(URI.create(redirect.getRedirectedUrl()));
            assertThat(link.isBrowserExecutable()).isTrue();
            var download=browser.send(get.GET().build(),HttpResponse.BodyHandlers.ofInputStream());
            assertThat(download.statusCode()).isEqualTo(200);
            var check=MessageDigest.getInstance("SHA-256");
            try (var stream=new DigestInputStream(download.body(),check)) {stream.transferTo(OutputStream.nullOutputStream());}
            assertThat(HexFormat.of().formatHex(check.digest())).isEqualTo(sha);
            if (versioned) {
                s3.deleteObject(r->r.bucket(bucket).key(objectKey).versionId(row.getObjectVersionId()));
                var missing=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(URI.create(gatewayUrl)))
                        .andExpect(status().isNotFound()).andReturn().getResponse();
                assertThat(missing.getContentAsString()).doesNotContain(objectKey,"X-Amz-",gatewayUrl);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_download_record WHERE file_id=?",Integer.class,row.getId())).isOne();
                mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/aws/files/"+row.getId())
                        .header("Authorization",token).header("Idempotency-Key","absent-version")).andExpect(status().isNoContent());
                runRetentionJob(row.getId());
                assertThat(files.selectById(row.getId()).getStatus().name()).isEqualTo("DELETED");
            }
            if (!versioned) {
                mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/aws/files/"+row.getId())
                        .header("Authorization",token).header("Idempotency-Key","ordinary-purge")).andExpect(status().isNoContent());
                var recycled=files.selectById(row.getId());
                mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(URI.create(gatewayUrl)))
                        .andExpect(status().isForbidden());
                if (scenario.equals("copied-successor")) {
                    String reserved=row.readKey(),backup="operator-copy";
                    s3.copyObject(r->r.sourceBucket(bucket).sourceKey(reserved).destinationBucket(bucket).destinationKey(backup));
                    var successor=s3.copyObject(r->r.sourceBucket(bucket).sourceKey(backup).destinationBucket(bucket).destinationKey(reserved));
                    assertThat(s3.headObject(r->r.bucket(bucket).key(reserved)).metadata()).containsKey("publication-generation");
                    runRetentionJob(row.getId());
                    assertThat(jdbc.queryForObject("SELECT result->>'$.outcome' FROM tb_file_operation_task WHERE task_type='FILE_PURGE' AND business_id=?",
                            String.class,row.getId())).isEqualTo("REVIEW");
                    assertThat(s3.headObject(r->r.bucket(bucket).key(reserved)).eTag()).isEqualTo(successor.copyObjectResult().eTag());
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_publication_location WHERE file_id=? AND status='REVIEW'",
                            Integer.class,row.getId())).isPositive();
                } else {
                    runRetentionJob(row.getId());
                    assertThat(s3.listObjectsV2(r->r.bucket(bucket)).keyCount()).isZero();
                    assertThat(files.selectById(row.getId()).getStatus().name()).isEqualTo("DELETED");
                }
            }
            input.put("displayName",tiny?"cancel.json":"cancel.zip");
            var cancel = postUpload("initiate",input,"start-another",201);
            postUpload(cancel.get("uploadId").asText()+"/abort",null,"cancel",204);
            postUpload(cancel.get("uploadId").asText()+"/abort",null,"cancel",204);
            assertThat(s3.listMultipartUploads(r->r.bucket(bucket)).uploads())
                    .extracting(item->item.uploadId()).containsExactly(foreignUpload);
            s3.abortMultipartUpload(r->r.bucket(bucket).key(objectKey).uploadId(foreignUpload));
        }
    }

    private void runRetentionJob(long fileId) {
        var due=java.time.Instant.parse("1982-03-01T00:00:00Z");
        jdbc.update("UPDATE tb_file_object SET recycled_at=FROM_UNIXTIME(?),purge_after=FROM_UNIXTIME(?) WHERE id=?",
                due.minus(java.time.Duration.ofDays(30)).getEpochSecond(),due.getEpochSecond(),fileId);
        maintenance.purgeEligible(due,32);
    }
}
