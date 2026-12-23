package com.ruoyi.aws.storage;

import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.domain.FileObject;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.s3.paginators.ListMultipartUploadsIterable;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import java.net.URI;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class NamedUploadGatewayTest {
    private final S3ClientFactory factory = mock(S3ClientFactory.class);
    private final S3Client s3 = mock(S3Client.class);
    private final AwsStorageConfig config = new AwsStorageConfig();
    private final FileObject file = new FileObject();

    NamedUploadGatewayTest() {
        config.setBucket("test-bucket");
        file.setObjectKey("merchant/test/project/demo/objects/by-folder/docs/release.zip");
        when(factory.create(config)).thenReturn(s3);
        when(s3.getBucketVersioning(org.mockito.ArgumentMatchers.<Consumer<GetBucketVersioningRequest.Builder>>any()))
                .thenReturn(GetBucketVersioningResponse.builder().status("Enabled").build());
    }

    @Test
    void refusesAnExistingNamedS3ObjectBeforeOpeningAnUpload() {
        when(s3.headObject(org.mockito.ArgumentMatchers.<Consumer<HeadObjectRequest.Builder>>any()))
                .thenReturn(HeadObjectResponse.builder().contentLength(15L).build());

        assertThatThrownBy(() -> new S3ObjectGateway(factory).open(config,file,"test-nonce"))
                .isInstanceOf(S3ObjectGateway.NameExists.class);
        verify(s3,never()).createMultipartUpload(any(CreateMultipartUploadRequest.class));
    }

    @Test
    void namedUploadsNeverAdoptOrAbortAnUnknownMultipartUpload() {
        var pages = mock(ListMultipartUploadsIterable.class);
        when(s3.listMultipartUploadsPaginator(org.mockito.ArgumentMatchers.<Consumer<ListMultipartUploadsRequest.Builder>>any()))
                .thenReturn(pages);
        when(pages.iterator()).thenReturn(java.util.List.of(ListMultipartUploadsResponse.builder().uploads(
                MultipartUpload.builder().key(file.getObjectKey()).uploadId("unowned").build()).build()).iterator());

        var gateway = new S3ObjectGateway(factory);
        assertThatThrownBy(() -> gateway.open(config,file,"test-nonce")).isInstanceOf(S3ObjectGateway.NameExists.class);
        gateway.abort(config,file,null);
        verify(s3,never()).abortMultipartUpload(org.mockito.ArgumentMatchers.<Consumer<AbortMultipartUploadRequest.Builder>>any());
        verify(s3,never()).createMultipartUpload(any(CreateMultipartUploadRequest.class));
    }

    @Test
    void writesAZeroByteFolderMarkerWithAnOverwritePrecondition() {
        String key = "merchant/test/project/demo/objects/by-folder/docs/";
        new S3ObjectGateway(factory).createFolderMarker(config,key);
        var request = ArgumentCaptor.forClass(PutObjectRequest.class);
        var body = ArgumentCaptor.forClass(RequestBody.class);
        verify(s3).putObject(request.capture(),body.capture());
        assertThat(request.getValue().key()).isEqualTo(key);
        assertThat(request.getValue().ifNoneMatch()).isEqualTo("*");
        assertThat(body.getValue().optionalContentLength()).contains(0L);
    }

    @Test
    void removesTheExactManagedDirectoryMarkerVersion() {
        String key="merchant/test/project/demo/objects/by-folder/docs/";
        when(s3.headObject(org.mockito.ArgumentMatchers.<Consumer<HeadObjectRequest.Builder>>any()))
                .thenReturn(HeadObjectResponse.builder().contentLength(0L).eTag("etag").versionId("marker-version")
                        .metadata(java.util.Map.of("file-center-folder","1")).build())
                .thenThrow(S3Exception.builder().statusCode(404).build());
        new S3ObjectGateway(factory).removeFolderMarker(config,key);
        var request=ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(s3).deleteObject(request.capture());
        assertThat(request.getValue().key()).isEqualTo(key);
        assertThat(request.getValue().versionId()).isEqualTo("marker-version");
    }

    @Test
    void doesNotDeleteAnUnmanagedObjectAtTheMarkerPath() {
        String key="merchant/test/project/demo/objects/by-folder/docs/";
        when(s3.headObject(org.mockito.ArgumentMatchers.<Consumer<HeadObjectRequest.Builder>>any()))
                .thenReturn(HeadObjectResponse.builder().contentLength(0L).eTag("etag").versionId("external").build());
        assertThatThrownBy(()->new S3ObjectGateway(factory).removeFolderMarker(config,key))
                .isInstanceOf(S3ObjectGateway.UnprovenVersion.class);
        verify(s3,never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void servesAnUploadedHtmlObjectAsAnAttachment() {
        file.setDisplayName("说明.html");
        file.setContentType("text/html");
        file.setOrigin(com.ruoyi.aws.domain.AwsValues.FileOrigin.S3);
        file.setStatus(com.ruoyi.aws.domain.AwsValues.FileStatus.AVAILABLE);
        file.setStorageConfigId(1L);
        config.setId(1L);
        file.setObjectVersionId("immutable-version");
        var signer = S3Presigner.builder().region(Region.US_EAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test-key","test-secret")))
                .build();
        when(factory.presigner(config)).thenReturn(signer);
        var signed = new S3ObjectGateway(factory).signPublishedGet(config,file,Duration.ofMinutes(1));
        assertThat(URI.create(signed.url()).getQuery()).contains("response-content-disposition=attachment");
        assertThat(signed.isBrowserExecutable()).isTrue();
    }
}
