package com.ruoyi.aws.storage;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.net.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.env.MockEnvironment;
import com.ruoyi.aws.domain.*;
import com.ruoyi.aws.service.StorageFailure;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.*;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.s3control.S3ControlClient;
import software.amazon.awssdk.services.s3control.model.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@SuppressWarnings({"unchecked","rawtypes"})
class UploadStorageReviewTest {
    final S3Client s3=mock(S3Client.class,CALLS_REAL_METHODS);
    final S3ControlClient control=mock(S3ControlClient.class,CALLS_REAL_METHODS);
    final S3ClientFactory clients=mock(S3ClientFactory.class);
    final AwsStorageConfig config=new AwsStorageConfig();
    final FileObject file=new FileObject();
    final S3BatchChecksum batch=new S3BatchChecksum(clients,"role");

    UploadStorageReviewTest() {
        config.setBucket("bucket"); config.setRegion("eu-west-1"); config.setVerifiedAccountId("123456789012");
        config.setKmsKeyId("kms-key");
        file.setObjectKey("merchant/m/project/p/objects/a,+% 雪");
        when(clients.create(config)).thenReturn(s3);
        when(clients.batch(config)).thenReturn(control);
        doNothing().when(s3).close(); doNothing().when(control).close();
    }
    @Test void manualManifestEncodesTheObjectAndUsesSseS3AndASingleVersionedJob() throws Exception {
        doReturn(PutObjectResponse.builder().eTag("\"manifest\"").build()).when(s3).putObject(any(PutObjectRequest.class),any(RequestBody.class));
        doReturn(CreateJobResponse.builder().jobId("job").build()).when(control).createJob(any(CreateJobRequest.class));
        var h=new S3ObjectGateway.Identity("v,1","etag",1,"app",Map.of(),null);
        batch.start(config,file,h,"nonce");
        var req=ArgumentCaptor.forClass(PutObjectRequest.class);
        var body=ArgumentCaptor.forClass(RequestBody.class);
        verify(s3).putObject(req.capture(),body.capture());
        assertThat(req.getValue().serverSideEncryption()).isEqualTo(ServerSideEncryption.AES256);
        try (var stream=body.getValue().contentStreamProvider().newStream()) {
            String csv=new String(stream.readAllBytes(),StandardCharsets.UTF_8);
            assertThat(csv).contains("a%2C%2B%25%20%E9%9B%AA").endsWith(",\"v,1\"\n");
        }
        var created=ArgumentCaptor.forClass(CreateJobRequest.class);
        verify(control).createJob(created.capture());
        assertThat(created.getValue().operation().s3ComputeObjectChecksum().checksumTypeAsString()).isEqualTo("FULL_OBJECT");
        assertThat(created.getValue().manifest().spec().fields()).containsExactly(JobManifestFieldName.BUCKET,JobManifestFieldName.KEY,JobManifestFieldName.VERSION_ID);
        assertThat(created.getValue().clientRequestToken()).isEqualTo("nonce");
    }
    @Test void largeUnversionedPublicationCopiesBoundedRangesAndConditionsBothEnds() {
        long size=5L*1024*1024*1024+1;
        file.setSizeBytes(size); file.setSha256("a".repeat(64)); file.setContentType("application/zip");
        var metadata=new java.util.concurrent.atomic.AtomicReference<Map<String,String>>();
        doAnswer(inv->{
            if (metadata.get()==null) throw S3Exception.builder().statusCode(404).build();
            return HeadObjectResponse.builder().contentLength(size).eTag("copy-etag").metadata(metadata.get()).build();
        }).when(s3).headObject(any(HeadObjectRequest.class));
        doReturn(ListMultipartUploadsResponse.builder().build()).when(s3).listMultipartUploads(any(ListMultipartUploadsRequest.class));
        doAnswer(inv->{metadata.set(((CreateMultipartUploadRequest)inv.getArgument(0)).metadata());
            return CreateMultipartUploadResponse.builder().uploadId("snapshot-upload").build();
        }).when(s3).createMultipartUpload(any(CreateMultipartUploadRequest.class));
        doReturn(UploadPartCopyResponse.builder().copyPartResult(r->r.eTag("part")).build()).when(s3).uploadPartCopy(any(UploadPartCopyRequest.class));
        doReturn(CompleteMultipartUploadResponse.builder().eTag("copy-etag").build()).when(s3).completeMultipartUpload(any(CompleteMultipartUploadRequest.class));
        doReturn(AbortMultipartUploadResponse.builder().build()).when(s3).abortMultipartUpload(any(AbortMultipartUploadRequest.class));
        doReturn(ListPartsResponse.builder().build()).when(s3).listParts(any(ListPartsRequest.class));
        assertThat(new S3ObjectGateway(clients).publishSnapshot(config,file,"source-etag").etag()).isEqualTo("copy-etag");
        var parts=ArgumentCaptor.forClass(UploadPartCopyRequest.class);
        verify(s3,times(81)).uploadPartCopy(parts.capture());
        assertThat(parts.getAllValues()).allMatch(r->r.copySourceIfMatch().equals("source-etag"));
        assertThat(parts.getAllValues().getFirst().copySourceRange()).isEqualTo("bytes=0-67108863");
        assertThat(parts.getAllValues().getLast().copySourceRange()).isEqualTo("bytes=5368709120-5368709120");
        var complete=ArgumentCaptor.forClass(CompleteMultipartUploadRequest.class);
        verify(s3).completeMultipartUpload(complete.capture());
        assertThat(complete.getValue().ifNoneMatch()).isEqualTo("*");
    }

    @Test void interruptedReportReadIsRetryable() {
        doReturn(DescribeJobResponse.builder().job(JobDescriptor.builder().status(JobStatus.COMPLETE).build()).build())
                .when(control).describeJob(any(DescribeJobRequest.class));
        InputStream broken=new InputStream(){public int read() throws IOException {throw new IOException("transport");}};
        doReturn(new ResponseInputStream<>(GetObjectResponse.builder().contentLength(32L).build(),broken))
                .when(s3).getObject(any(GetObjectRequest.class));
        assertThatThrownBy(()->batch.poll(config,file,null,"nonce","job")).isInstanceOf(SdkClientException.class);
    }
    @Test void abortProvesOriginalUploadHasNoRemainingParts() {
        doReturn(AbortMultipartUploadResponse.builder().build()).when(s3).abortMultipartUpload(any(AbortMultipartUploadRequest.class));
        doReturn(ListPartsResponse.builder().parts(Part.builder().partNumber(1).build()).build(),
                ListPartsResponse.builder().build()).when(s3).listParts(any(ListPartsRequest.class));
        doReturn(ListMultipartUploadsResponse.builder().build()).when(s3).listMultipartUploads(any(ListMultipartUploadsRequest.class));
        new S3ObjectGateway(clients).abort(config,file,"original");
        var listed=ArgumentCaptor.forClass(ListPartsRequest.class);
        verify(s3,times(2)).listParts(listed.capture());
        assertThat(listed.getAllValues()).allMatch(r->r.uploadId().equals("original"));
        verify(s3,times(2)).abortMultipartUpload(any(AbortMultipartUploadRequest.class));
    }
    @Test void explicitAwsEndpointUsesRegionalS3ControlAndVirtualHostMustResolveSafely() throws Exception {
        var env=new MockEnvironment();
        env.setActiveProfiles("local");
        var cipher=new AwsCredentialCipher("",env);
        String aws="https://s3.eu-west-1.amazonaws.com",base="https://objects.example.test",bucketHost="bucket.objects.example.test";
        config.setEndpoint(aws); config.setAccessKeyCiphertext(cipher.encrypt("test")); config.setSecretKeyCiphertext(cipher.encrypt("test"));
        var lookups=new AtomicInteger();
        var policy=new EndpointPolicy(aws+","+base+",https://"+bucketHost,false,env,host->{
            if (host.equals(bucketHost)) {lookups.incrementAndGet();return new InetAddress[]{InetAddress.getLoopbackAddress()};}
            return new InetAddress[]{InetAddress.getByName("93.184.216.34")};
        });
        var factory=new S3ClientFactory(cipher,policy);
        try {
            assertThatCode(()->{try(var client=factory.batch(config)) {assertThat(client).isNotNull();}}).doesNotThrowAnyException();
            config.setEndpoint(base);config.setPathStyleAccess(false);
            assertThatThrownBy(()->new S3ObjectGateway(factory).sign(config,file,"id",1,10)).isInstanceOf(StorageFailure.class);
            assertThat(lookups).hasPositiveValue();
        } finally {factory.close();policy.close();}
    }
}
