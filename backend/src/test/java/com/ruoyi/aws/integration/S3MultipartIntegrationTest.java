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
    @Autowired com.ruoyi.aws.mapper.AwsStorageConfigMapper configs;
    @TempDir Path temp;

    JsonNode postUpload(String path,Object body,String key,int expected) throws Exception {
        var request = post("/api/aws/uploads/"+path).header("Authorization",token).header("Idempotency-Key",key);
        if (body != null) request.contentType("application/json").content(json.writeValueAsBytes(body));
        var result=mvc.perform(request).andReturn();
        if (result.getResponse().getStatus()!=expected)
            throw new AssertionError("Upload "+path+" expected "+expected+" but received "+result.getResponse().getStatus(),result.getResolvedException());
        byte[] bytes=result.getResponse().getContentAsByteArray();
        return bytes.length == 0 ? null : json.readTree(bytes).get("data");
    }

    @Autowired com.ruoyi.aws.storage.S3ObjectGateway gateway;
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

    @Test void ordinaryBucketDownloadWorksWithOnlyTheRedirectLocation() throws Exception {
        String bucket="ordinary-"+UUID.randomUUID(),key="merchant/a/project/b/objects/legacy-key";
        byte[] content="legacy downloadable content".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try (var client=S3Client.builder().endpointOverride(URI.create(endpoint())).forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test","test")))
                .region(Region.US_EAST_1).build()) {
            client.createBucket(r->r.bucket(bucket));
            var source=client.putObject(r->r.bucket(bucket).key(key),software.amazon.awssdk.core.sync.RequestBody.fromBytes(content));
            var c=configs.selectById(config);
            c.setBucket(bucket); c.setRegion("us-east-1"); c.setPathStyleAccess(true); c.setEndpoint(endpoint());
            c.setAccessKeyCiphertext(cipher.encrypt("test")); c.setSecretKeyCiphertext(cipher.encrypt("test"));
            var f=new com.ruoyi.aws.domain.FileObject(); f.setStorageConfigId(config); f.setId(24L);
            f.setObjectKey(key); f.setEtag(source.eTag()); f.setSizeBytes((long)content.length);
            f.setSha256(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)));
            f.setStatus(com.ruoyi.aws.domain.AwsValues.FileStatus.AVAILABLE); f.setOrigin(com.ruoyi.aws.domain.AwsValues.FileOrigin.S3);
            assertThat(gateway.inspectMigrationCopy(c,f,null,source.eTag()).versioned()).isFalse();
            var link=gateway.signPublishedGet(c,f,java.time.Duration.ofMinutes(1));
            assertThat(link.isBrowserExecutable()).isTrue();
            client.putObject(r->r.bucket(bucket).key(key),software.amazon.awssdk.core.sync.RequestBody.fromString("new content"));
            var get=HttpRequest.newBuilder(URI.create(link.url())).GET().build();
            assertThat(HttpClient.newHttpClient().send(get,HttpResponse.BodyHandlers.ofByteArray()).body()).isEqualTo(content);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void browserStreamsTwoSignedPartsAndAbortReleasesSecondReservation(boolean versioned) throws Exception {
        String bucket = "upload-"+UUID.randomUUID();
        try (var s3 = S3Client.builder().endpointOverride(URI.create(endpoint())).forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test","test")))
                .region(Region.US_EAST_1).build()) {
            s3.createBucket(r->r.bucket(bucket));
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
            String sha = HexFormat.of().formatHex(digest.digest());
            var input = new HashMap<String,Object>(Map.of("projectId",project.get("id").longValue(),"folderId",project.get("rootFolderId").longValue(),
                    "sizeBytes",partSize+1,"displayName","release.zip","contentType","application/zip","sha256",sha));
            var session = postUpload("initiate",input,"start",201);
            assertThat(postUpload("initiate",input,"start",201)).isEqualTo(session);
            String upload = session.get("uploadId").asText();
            String objectKey = jdbc.queryForObject("SELECT object_key FROM tb_file_object WHERE id=?",String.class,session.get("fileId").longValue());
            // A CreateMultipartUpload retry can leave a second provider session at the durable reservation's key.
            s3.createMultipartUpload(r->r.bucket(bucket).key(objectKey));
            assertThat(session.get("partSizeBytes").asInt()).isEqualTo(partSize);
            var parts = new ArrayList<Map<String,Object>>();
            HttpClient browser = HttpClient.newHttpClient();
            for (int i=1; i<=2; i++) {
                String url = postUpload(upload+"/parts/sign",Map.of("partNumber",i),"unused",200).get("url").asText();
                assertThat(url).contains("X-Amz-Expires=900");
                var put = HttpRequest.newBuilder(URI.create(url)).PUT(HttpRequest.BodyPublishers.ofFile(i==1?first:second)).build();
                var reply = browser.send(put,HttpResponse.BodyHandlers.discarding());
                assertThat(reply.statusCode()).isEqualTo(200);
                parts.add(Map.of("partNumber",i,"etag",reply.headers().firstValue("ETag").orElseThrow()));
            }
            // LocalStack lacks Batch Operations. Its multipart HEAD alone must leave confirmation pending.
            var complete = Map.of("sha256",sha,"parts",parts);
            postUpload(upload+"/complete",complete,"finish",202);
            postUpload(upload+"/complete",complete,"finish",202);
            var header = s3.headObject(r->r.bucket(bucket).key(objectKey));
            assertThat(header.contentLength()).isEqualTo(partSize+1L);
            assertThat(header.metadata()).containsEntry("sha256",sha);
            // The emulator does not implement S3 Batch. Supply its report digest at that single boundary.
            when(batch.start(any(),any(),any(),anyString())).thenReturn("checksum-job");
            when(batch.poll(any(),any(),any(),anyString(),eq("checksum-job"))).thenReturn(sha);
            ReflectionTestUtils.invokeMethod(uploads,"recover",Long.parseLong(upload));
            ReflectionTestUtils.invokeMethod(uploads,"recover",Long.parseLong(upload));
            var published=postUpload(upload+"/complete",complete,"finish",200);
            assertThat(published.get("status").asText()).isEqualTo("AVAILABLE");
            if (versioned) assertThat(published.path("objectVersionId").asText()).isEqualTo(header.versionId()).isNotBlank();
            var row=files.selectById(published.get("id").asLong());
            if (!versioned) assertThat(row.getPublishedObjectKey()).contains(".file-center/published/").endsWith(sha);
            var storage=configs.selectById(config);
            s3.putObject(r->r.bucket(bucket).key(objectKey),software.amazon.awssdk.core.sync.RequestBody.fromString("replacement"));
            s3.deleteObject(r->r.bucket(bucket).key(objectKey));
            assertThat(gateway.headPublished(storage,row).length()).isEqualTo(partSize+1L);
            var link=gateway.signPublishedGet(storage,row,java.time.Duration.ofMinutes(1));
            var get=HttpRequest.newBuilder(URI.create(link.url()));
            assertThat(link.isBrowserExecutable()).isTrue();
            var download=browser.send(get.GET().build(),HttpResponse.BodyHandlers.ofInputStream());
            assertThat(download.statusCode()).isEqualTo(200);
            var check=MessageDigest.getInstance("SHA-256");
            try (var stream=new DigestInputStream(download.body(),check)) {stream.transferTo(OutputStream.nullOutputStream());}
            assertThat(HexFormat.of().formatHex(check.digest())).isEqualTo(sha);
            input.put("displayName","cancel.zip");
            var cancel = postUpload("initiate",input,"start-another",201);
            postUpload(cancel.get("uploadId").asText()+"/abort",null,"cancel",204);
            postUpload(cancel.get("uploadId").asText()+"/abort",null,"cancel",204);
            assertThat(s3.listMultipartUploads(r->r.bucket(bucket)).uploads()).isEmpty();
        }
    }
}
