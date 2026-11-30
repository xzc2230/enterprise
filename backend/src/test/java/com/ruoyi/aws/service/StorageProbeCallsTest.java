package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.AwsStorageConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorageProbeCallsTest {
    private static final String SHA256 = "S/USLzRFVMU73i67jNK349FgCtYxw4Wl18ziPHeFRZo=";
    private final S3Client s3 = mock(S3Client.class);
    private final AwsStorageConfig row = new AwsStorageConfig();
    private final StorageProbeVerifier.Deadline deadline = new StorageProbeVerifier.Deadline();
    private final PutObjectResponse written = PutObjectResponse.builder().versionId("v1").eTag("etag-1").build();

    StorageProbeCallsTest() {
        row.setBucket("approved-bucket");
    }

    @Test
    void versionReadPermissionAloneCannotVerifyCurrentObjectAccess() {
        var denied = S3Exception.builder().statusCode(403).build();
        when(s3.headObject(any(HeadObjectRequest.class))).thenAnswer(call -> {
            var request = call.<HeadObjectRequest>getArgument(0);
            if (request.versionId() == null) throw denied;
            return head().build();
        });
        assertThatThrownBy(() -> StorageProbeCalls.checkCurrent(s3, row, "object", written, deadline)).isSameAs(denied);
    }

    @ParameterizedTest
    @ValueSource(strings = {"checksum", "length", "version", "missing-version", "etag", "missing-etag"})
    void rejectsCurrentObjectWithMissingOrMismatchedWriteEvidence(String field) {
        var current = head();
        switch (field) {
            case "checksum" -> current.checksumSHA256("other");
            case "length" -> current.contentLength(2L);
            case "version" -> current.versionId("other");
            case "missing-version" -> current.versionId(null);
            case "etag" -> current.eTag("other");
            case "missing-etag" -> current.eTag(null);
        }
        when(s3.headObject(any(HeadObjectRequest.class))).thenReturn(current.build());
        assertThatThrownBy(() -> StorageProbeCalls.checkCurrent(s3, row, "object", written, deadline))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void verifiesSingleByteKmsWriteAndCurrentChecksumWithAnUnversionedResponse() {
        row.setKmsKeyId("test-key");
        var unversioned = PutObjectResponse.builder().build();
        when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenAnswer(call -> {
            var request = call.<PutObjectRequest>getArgument(0);
            assertThat(request.checksumSHA256()).isEqualTo(SHA256);
            assertThat(request.ssekmsKeyId()).isEqualTo("test-key");
            assertThat(request.serverSideEncryption()).isEqualTo(ServerSideEncryption.AWS_KMS);
            assertThat(call.<RequestBody>getArgument(1).contentStreamProvider().newStream().readAllBytes()).containsExactly(1);
            return unversioned;
        });
        var put = StorageProbeCalls.put(s3, row, "object", deadline);
        when(s3.headObject(any(HeadObjectRequest.class))).thenAnswer(call -> {
            var request = call.<HeadObjectRequest>getArgument(0);
            assertThat(request.bucket()).isEqualTo("approved-bucket");
            assertThat(request.key()).isEqualTo("object");
            assertThat(request.versionId()).isNull();
            assertThat(request.checksumMode()).isEqualTo(ChecksumMode.ENABLED);
            return head().versionId(null).eTag(null).build();
        });
        StorageProbeCalls.checkCurrent(s3, row, "object", put, deadline);
    }

    private static HeadObjectResponse.Builder head() {
        return HeadObjectResponse.builder().versionId("v1").eTag("etag-1").contentLength(1L).checksumSHA256(SHA256);
    }

    @Test
    void matchingVersionAndEtagVerifyTheAcknowledgedCurrentObject() {
        when(s3.headObject(any(HeadObjectRequest.class))).thenReturn(head().build());
        StorageProbeCalls.checkCurrent(s3, row, "object", written, deadline);
    }
}
