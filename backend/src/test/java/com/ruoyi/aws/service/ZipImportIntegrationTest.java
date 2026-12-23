package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.ruoyi.aws.dto.UploadCompleteRequest;
import com.ruoyi.aws.storage.S3ObjectGateway;
import com.ruoyi.aws.storage.ZipImportObjects;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestPropertySource(properties = "aws.zip-import.poll-ms=3600000")
class ZipImportIntegrationTest extends ProjectHttpFixture {
    @MockBean S3ObjectGateway gateway;
    @MockBean ZipImportObjects objects;
    @Autowired ZipImportJournal journal;
    @Autowired ZipImportWorker worker;

    @Test void batchesSignaturesAndReportsUploadedPartsOnlyOnStart() throws Exception {
        var project = created();
        String id = UUID.randomUUID().toString();
        long bytes = UploadPolicy.PART_SIZE * 2 + 57;
        var start = Map.of("id", id, "projectId", project.path("id").asLong(), "parentId", project.path("rootFolderId").asLong(),
                "version", "batch-test", "sizeBytes", bytes, "sha256", MetadataAccess.hash("fixture"));
        var lengths = List.of(UploadPolicy.PART_SIZE, UploadPolicy.PART_SIZE, 57L);
        var expiresAt = Instant.now().plusSeconds(900);
        when(gateway.open(any(), any(), eq(id))).thenReturn("multipart");
        when(gateway.signParts(any(), any(), eq("multipart"), eq(lengths))).thenReturn(IntStream.rangeClosed(1, 3)
                .mapToObj(part -> new S3ObjectGateway.SignedPart(part, "https://upload.test/" + part, expiresAt)).toList());
        when(gateway.uploadedParts(any(), any(), eq("multipart"), eq(lengths)))
                .thenReturn(List.of(new UploadCompleteRequest.Part(1, "saved-1")));

        var first = api("", start);
        assertThat(first.path("uploadParts").size()).isEqualTo(3);
        assertThat(first.path("uploadParts").get(2).path("partNumber").asInt()).isEqualTo(3);
        assertThat(first.path("uploadedParts").isEmpty()).isTrue();
        var resumed = api("", start);
        assertThat(resumed.path("id").asText()).isEqualTo(id);
        assertThat(resumed.path("uploadParts").size()).isEqualTo(3);
        assertThat(resumed.path("uploadedParts").get(0).path("etag").asText()).isEqualTo("saved-1");
        var progress = json.readTree(mvc.perform(get("/api/aws/zip-imports/" + id).header("Authorization", token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).path("data");
        assertThat(progress.has("uploadParts")).isFalse();
        verify(gateway, times(1)).open(any(), any(), eq(id));
        verify(gateway, times(2)).signParts(any(), any(), eq("multipart"), eq(lengths));
    }

    @Test void resumesAtVerifiedEntriesAndMakesTheTreeAndManifestAvailableTogether() throws Exception {
        var project = created();
        long projectId = project.path("id").asLong();
        long parent = project.path("rootFolderId").asLong();
        String id = UUID.randomUUID().toString();
        byte[] zip = archive(List.of("a.js", "b.js", "empty/"));
        String sha = sha(zip);
        var s3 = stubArchive(id, zip, sha);
        var manifest = new AtomicReference<JsonNode>();
        var interrupt = new AtomicBoolean(true);
        var firstFileStarted = new CountDownLatch(1);
        when(objects.put(eq(s3), any(), anyString(), anyString(), anyLong(), anyString(), eq(id), any())).thenAnswer(
                invocation -> {
                    String key = invocation.getArgument(2);
                    if (key.endsWith("/a.js")) firstFileStarted.countDown();
                    if (key.endsWith("/b.js") && interrupt.getAndSet(false)) {
                        if (!firstFileStarted.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("a.js did not start");
                        throw SdkClientException.create("simulated worker interruption");
                    }
                    if (key.endsWith("/hot-update.json"))
                        manifest.set(json.readTree(Files.readAllBytes(invocation.getArgument(7, Path.class))));
                    return new ZipImportObjects.Receipt("version", "etag");
                });

        assertThat(api("", Map.of("id", id, "projectId", projectId, "parentId", parent,
                "version", "1.4.0", "sizeBytes", zip.length, "sha256", sha)).path("status").asText()).isEqualTo("UPLOADING");
        mvc.perform(post("/api/aws/folders").header("Authorization", token).contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("projectId", projectId, "parentId", parent, "folderName", "1.4.0"))))
                .andExpect(status().isConflict());
        complete(id, sha);
        worker.process(journal.claim());
        assertThat(journal.get(id, false).completed()).isEqualTo(1);
        assertThat(journal.get(id, false).state()).isEqualTo("RETRY");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_folder WHERE parent_id=?", Integer.class, parent)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_object WHERE project_id=?", Integer.class, projectId)).isZero();

        api("/" + id + "/retry", Map.of());
        worker.process(journal.claim());
        var done = journal.get(id, false);
        assertThat(done.state()).isEqualTo("SUCCEEDED");
        assertThat(done.completed()).isEqualTo(2);
        assertThat(done.directories()).isEqualTo(2);
        assertThat(done.manifest()).isNotNull();
        assertThat(jdbc.queryForList("SELECT folder_name FROM tb_file_folder WHERE project_id=?", String.class, projectId))
                .contains("1.4.0", "remote-assets", "empty");
        assertThat(jdbc.queryForList("SELECT display_name FROM tb_file_object WHERE project_id=? AND status='AVAILABLE'",
                String.class, projectId)).containsExactlyInAnyOrder("a.js", "b.js", "hot-update.json");
        assertThat(manifest.get().path("files").get(0).path("path").asText()).isEqualTo("remote-assets/a.js");
        assertThat(manifest.get().path("files").get(0).path("sha256").asText()).isEqualTo(MetadataAccess.hash("a"));
        assertThat(manifest.get().path("files").get(0).path("versionId").asText()).isEqualTo("version");
        verify(objects, times(1)).put(eq(s3), any(), endsWith("/a.js"), anyString(), anyLong(), anyString(), eq(id), any());
    }

    @Test void rolls128TransfersAndPublishesAcrossMultipleMetadataBatches() throws Exception {
        var project = created();
        long projectId = project.path("id").asLong();
        String id = UUID.randomUUID().toString();
        var paths = IntStream.rangeClosed(0, 128)
                .mapToObj(index -> String.format(Locale.ROOT, "f%03d/file.js", index)).toList();
        byte[] zip = archive(paths);
        String sha = sha(zip);
        var s3 = stubArchive(id, zip, sha);
        var firstWave = new CountDownLatch(128);
        var nextFile = new CountDownLatch(1);
        var active = new AtomicInteger();
        var peak = new AtomicInteger();
        var manifest = new AtomicReference<JsonNode>();
        when(objects.put(eq(s3), any(), anyString(), anyString(), anyLong(), anyString(), eq(id), any())).thenAnswer(call -> {
            String key = call.getArgument(2);
            if (key.endsWith("/f128/file.js")) {
                nextFile.countDown();
                return new ZipImportObjects.Receipt(null, "physical-etag");
            }
            if (key.endsWith("/file.js")) {
                peak.accumulateAndGet(active.incrementAndGet(), Math::max);
                firstWave.countDown();
                try {
                    if (!firstWave.await(15, TimeUnit.SECONDS) ||
                            (key.endsWith("/f000/file.js") && !nextFile.await(15, TimeUnit.SECONDS)))
                        throw new IllegalStateException("ZIP transfers did not roll at 128");
                } finally {
                    active.decrementAndGet();
                }
            }
            if (key.endsWith("/hot-update.json")) manifest.set(json.readTree(Files.readAllBytes(call.getArgument(7, Path.class))));
            return new ZipImportObjects.Receipt("version", "etag");
        });

        assertThat(api("", Map.of("id", id, "projectId", projectId, "parentId", project.path("rootFolderId").asLong(),
                "version", "1.5.0", "sizeBytes", zip.length, "sha256", sha)).path("status").asText()).isEqualTo("UPLOADING");
        complete(id, sha);
        worker.process(journal.claim());
        var done = journal.get(id, false);
        assertThat(peak.get()).isEqualTo(128);
        assertThat(done.state()).isEqualTo("SUCCEEDED");
        assertThat(done.completed()).isEqualTo(129);
        assertThat(done.directories()).isEqualTo(130);
        assertThat(done.manifest()).isNotNull();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM tb_zip_import_entry e JOIN tb_file_object f ON f.id=e.file_id
                JOIN tb_file_publication_location l ON l.file_id=f.id
                JOIN tb_file_folder d ON d.id=f.folder_id
                WHERE e.import_id=? AND f.status='AVAILABLE' AND l.status='READY'
                  AND BINARY e.physical_key=BINARY l.physical_key AND BINARY e.read_key=BINARY l.read_key
                  AND d.folder_name=IF(e.relative_path='hot-update.json','1.5.0',
                    SUBSTRING_INDEX(SUBSTRING_INDEX(e.relative_path,'/',2),'/',-1))
                """, Integer.class, id)).isEqualTo(130);
        var manifestPaths = manifest.get().path("files").findValuesAsText("path");
        assertThat(manifestPaths).containsExactlyElementsOf(paths.stream().map(path -> "remote-assets/" + path).toList());
        assertThat(manifest.get().path("files").get(128).path("s3Key").asText())
                .contains("/.file-center/published/zip-import/" + id + "/");
    }

    private S3Client stubArchive(String id, byte[] zip, String sha) {
        var s3 = mock(S3Client.class);
        when(gateway.open(any(), any(), eq(id))).thenReturn("multipart");
        when(gateway.head(any(), any(), isNull())).thenReturn(null);
        when(gateway.complete(any(), any(), eq("multipart"), anyList(), anyLong())).thenReturn(
                new S3ObjectGateway.Identity("source-version", "source-etag", zip.length, "application/zip",
                        Map.of("upload-session", id, "sha256", sha), null));
        when(objects.open(any())).thenReturn(s3);
        when(s3.getObject(anyConsumer(GetObjectRequest.Builder.class))).thenAnswer(invocation ->
                new ResponseInputStream<>(GetObjectResponse.builder().versionId("source-version").eTag("source-etag")
                        .contentLength((long) zip.length).build(), new ByteArrayInputStream(zip)));
        when(s3.listObjectsV2(anyConsumer(ListObjectsV2Request.Builder.class))).thenReturn(ListObjectsV2Response.builder().build());
        return s3;
    }

    private void complete(String id, String sha) throws Exception {
        assertThat(api("/" + id + "/complete", Map.of("sha256", sha,
                "parts", List.of(Map.of("partNumber", 1, "etag", "part")))).path("status").asText()).isEqualTo("QUEUED");
    }

    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private JsonNode api(String path, Object body) throws Exception {
        return json.readTree(mvc.perform(post("/api/aws/zip-imports" + path).header("Authorization", token)
                .contentType("application/json").content(json.writeValueAsBytes(body))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray()).path("data");
    }

    private static <T> Consumer<T> anyConsumer(Class<T> type) { return any(); }

    private static byte[] archive(List<String> names) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (String name : names) {
                zip.putNextEntry(new ZipEntry("remote-assets/" + name));
                if (!name.endsWith("/")) zip.write(name.charAt(0));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
