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
import software.amazon.awssdk.services.s3.model.GetBucketVersioningResponse;
import software.amazon.awssdk.services.s3.model.GetBucketVersioningRequest;
import software.amazon.awssdk.services.s3.model.BucketVersioningStatus;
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
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(longs={1L,5242880L,5242881L})
    void rangeHeaderRespectsTheMinimumCopySourceSize(long size) throws Exception {
        file.setSizeBytes(size); file.setSha256("a".repeat(64)); file.setContentType("application/json");
        String key="merchant/m/project/p/.file-center/published/file/"+UUID.randomUUID()+"/"+file.getSha256();
        String policy=java.nio.file.Files.readString(java.nio.file.Path.of("..","docker","aws","file-center-reserved-prefix-policy.json"))
                .replace("YOUR_BUCKET","bucket").replace("YOUR_PROJECT_ROOT","merchant/m/project/p")
                .replace("YOUR_ACCOUNT_ID",config.getVerifiedAccountId()).replace("YOUR_FILE_CENTER_ROLE","FileCenter");
        doReturn(software.amazon.awssdk.services.s3.model.GetBucketPolicyResponse.builder().policy(policy).build()).when(s3)
                .getBucketPolicy(any(software.amazon.awssdk.services.s3.model.GetBucketPolicyRequest.class));
        doThrow(S3Exception.builder().statusCode(404).build()).when(s3).headObject(any(HeadObjectRequest.class));
        doReturn(CreateMultipartUploadResponse.builder().uploadId("one").build()).when(s3).createMultipartUpload(any(CreateMultipartUploadRequest.class));
        doReturn(UploadPartCopyResponse.builder().copyPartResult(r->r.eTag("part")).build()).when(s3).uploadPartCopy(any(UploadPartCopyRequest.class));
        doReturn(CompleteMultipartUploadResponse.builder().eTag("done").build()).when(s3).completeMultipartUpload(any(CompleteMultipartUploadRequest.class));
        var origin=new AwsStorageConfig();
        origin.setBucket("source-bucket"); origin.setRegion("eu-west-1"); origin.setVerifiedAccountId("234567890123");
        new S3ObjectGateway(clients).stageMigration(origin,config,file,file.getObjectKey(),"source-version","source-tag",key,()->{});
        var sent=ArgumentCaptor.forClass(UploadPartCopyRequest.class);
        verify(s3).uploadPartCopy(sent.capture());
        assertThat(sent.getValue().copySourceRange()).isEqualTo(size<=5242880L?null:"bytes=0-5242880");
        assertThat(sent.getValue().copySourceIfMatch()).isEqualTo("source-tag");
        assertThat(sent.getValue().expectedSourceBucketOwner()).isEqualTo(origin.getVerifiedAccountId());
        assertThat(sent.getValue().expectedBucketOwner()).isEqualTo(config.getVerifiedAccountId());
    }

    @Test void largeUnversionedPublicationCopiesBoundedRangesAndConditionsBothEnds() {
        long size=5L*1024*1024*1024+1;
        file.setSizeBytes(size); file.setSha256("a".repeat(64)); file.setContentType("application/zip");
        var metadata=new java.util.concurrent.atomic.AtomicReference<Map<String,String>>();
        doAnswer(inv->{
            if (metadata.get()==null) throw S3Exception.builder().statusCode(404).build();
            return HeadObjectResponse.builder().contentLength(size).eTag("copy-etag").metadata(metadata.get()).build();
        }).when(s3).headObject(any(HeadObjectRequest.class));
        doReturn(ListMultipartUploadsResponse.builder().uploads(MultipartUpload.builder().key(S3PublicationSnapshot.key(file)).uploadId("other-owner").build()).build()).when(s3).listMultipartUploads(any(ListMultipartUploadsRequest.class));
        doAnswer(inv->{metadata.set(((CreateMultipartUploadRequest)inv.getArgument(0)).metadata());
            return CreateMultipartUploadResponse.builder().uploadId("snapshot-upload").build();
        }).when(s3).createMultipartUpload(any(CreateMultipartUploadRequest.class));
        doReturn(UploadPartCopyResponse.builder().copyPartResult(r->r.eTag("part")).build()).when(s3).uploadPartCopy(any(UploadPartCopyRequest.class));
        doReturn(CompleteMultipartUploadResponse.builder().eTag("copy-etag").build()).when(s3).completeMultipartUpload(any(CompleteMultipartUploadRequest.class));
        doReturn(AbortMultipartUploadResponse.builder().build()).when(s3).abortMultipartUpload(any(AbortMultipartUploadRequest.class));
        doReturn(ListPartsResponse.builder().build()).when(s3).listParts(any(ListPartsRequest.class));
        assertThat(new S3ObjectGateway(clients).publishSnapshot(config,file,file.getObjectKey(),null,"source-etag",S3PublicationSnapshot.key(file),()->{}).etag()).isEqualTo("copy-etag");
        var parts=ArgumentCaptor.forClass(UploadPartCopyRequest.class);
        verify(s3,times(81)).uploadPartCopy(parts.capture());
        assertThat(parts.getAllValues()).allMatch(r->r.copySourceIfMatch().equals("source-etag"));
        assertThat(parts.getAllValues().getFirst().copySourceRange()).isEqualTo("bytes=0-67108863");
        assertThat(parts.getAllValues().getLast().copySourceRange()).isEqualTo("bytes=5368709120-5368709120");
        var complete=ArgumentCaptor.forClass(CompleteMultipartUploadRequest.class);
        verify(s3).completeMultipartUpload(complete.capture());
        assertThat(complete.getValue().ifNoneMatch()).isEqualTo("*");
        assertThat(parts.getAllValues()).allMatch(r->r.uploadId().equals("snapshot-upload"));
    }

    @Test void expiredCopyCanOnlyAbortItsOwnMpuAndUnacknowledgedCompletionNeedsReview() throws Exception {
        long size=5L*1024*1024*1024+1;
        file.setSizeBytes(size); file.setSha256("b".repeat(64)); file.setContentType("application/zip");
        var entered=new java.util.concurrent.CountDownLatch(1);
        var resume=new java.util.concurrent.CountDownLatch(1);
        var owner=new AtomicInteger(1);
        var now=new java.util.concurrent.atomic.AtomicLong();
        var expires=new java.util.concurrent.atomic.AtomicLong(300);
        var made=new java.util.concurrent.ConcurrentHashMap<String,Map<String,String>>();
        var published=new java.util.concurrent.ConcurrentHashMap<String,Map<String,String>>();
        var completedIds=new java.util.concurrent.CopyOnWriteArrayList<String>();
        var abortedIds=new java.util.concurrent.CopyOnWriteArrayList<String>();
        doAnswer(call->{
            var r=call.getArgument(0,HeadObjectRequest.class);
            if (!published.containsKey(r.key())) throw S3Exception.builder().statusCode(404).build();
            return HeadObjectResponse.builder().contentLength(size).eTag("final").metadata(published.get(r.key())).build();
        }).when(s3).headObject(any(HeadObjectRequest.class));
        doAnswer(call->{
            var r=call.getArgument(0,CreateMultipartUploadRequest.class);
            made.put(r.key(),r.metadata());
            return CreateMultipartUploadResponse.builder().uploadId(r.key()+"-mpu").build();
        }).when(s3).createMultipartUpload(any(CreateMultipartUploadRequest.class));
        doAnswer(call->{
            var r=call.getArgument(0,UploadPartCopyRequest.class);
            if ("first-mpu".equals(r.uploadId()) && r.partNumber()==1) {
                entered.countDown();
                assertThat(resume.await(20,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            } else now.addAndGet(20);
            return UploadPartCopyResponse.builder().copyPartResult(b->b.eTag("part")).build();
        }).when(s3).uploadPartCopy(any(UploadPartCopyRequest.class));
        doAnswer(call->{
            var r=call.getArgument(0,CompleteMultipartUploadRequest.class);
            published.put(r.key(),made.get(r.key())); completedIds.add(r.uploadId());
            throw S3Exception.builder().statusCode(404).awsErrorDetails(software.amazon.awssdk.awscore.exception.AwsErrorDetails.builder()
                    .errorCode("NoSuchUpload").build()).build();
        }).when(s3).completeMultipartUpload(any(CompleteMultipartUploadRequest.class));
        doAnswer(call->{abortedIds.add(call.getArgument(0,AbortMultipartUploadRequest.class).uploadId());
            return AbortMultipartUploadResponse.builder().build();}).when(s3).abortMultipartUpload(any(AbortMultipartUploadRequest.class));
        doReturn(ListPartsResponse.builder().build()).when(s3).listParts(any(ListPartsRequest.class));
        java.util.function.IntFunction<Runnable> pulse=generation->()->{
            if (owner.get()!=generation || now.get()>=expires.get()) throw StorageFailure.metadataConflict();
            expires.set(now.get()+300);
        };
        var gateway=new S3ObjectGateway(clients);
        try (var workers=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var old=workers.submit(()->gateway.publishSnapshot(config,file,file.getObjectKey(),null,"src","first",pulse.apply(1)));
            assertThat(entered.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            now.set(301); owner.set(2); expires.set(601);
            assertThatThrownBy(()->gateway.publishSnapshot(config,file,file.getObjectKey(),null,"src","second",pulse.apply(2)))
                    .isInstanceOf(S3ObjectGateway.UnprovenVersion.class);
            assertThat(now.get()).isGreaterThan(900);
            assertThat(abortedIds).isEmpty(); // NoSuchUpload goes straight to the final HEAD.
            var beforeResume=List.copyOf(abortedIds);
            resume.countDown();
            assertThatThrownBy(()->old.get(10,java.util.concurrent.TimeUnit.SECONDS)).hasCauseInstanceOf(StorageFailure.class);
            assertThat(abortedIds.subList(beforeResume.size(),abortedIds.size())).containsExactly("first-mpu");
            assertThat(completedIds).containsExactly("second-mpu");
        } finally { resume.countDown(); }
    }

    @Test void deployedPolicyScopesWritesToTheReservedNamespaceAndOneDedicatedPrincipal() throws Exception {
        String template=java.nio.file.Files.readString(java.nio.file.Path.of("..","docker","aws","file-center-reserved-prefix-policy.json"));
        String valid=template.replace("YOUR_PROJECT_ROOT","merchant/m/project/p").replace("YOUR_BUCKET","bucket")
                .replace("YOUR_ACCOUNT_ID",config.getVerifiedAccountId()).replace("YOUR_FILE_CENTER_ROLE","FileCenter");
        String key="merchant/m/project/p/.file-center/published/x";
        assertThat(ReservedPrefixPolicy.protects(valid,config,key)).isTrue();
        assertThat(ReservedPrefixPolicy.protects(valid,config,key.replace("/p/","/other/"))).isFalse();
        assertThat(ReservedPrefixPolicy.protects(valid.replace("s3:PutObject\"","s3:GetObject\""),config,key)).isFalse();
        assertThat(ReservedPrefixPolicy.protects(valid.replace("role/FileCenter","role/*"),config,key)).isFalse();
        assertThat(ReservedPrefixPolicy.protects(valid.replace("ArnNotEquals","ArnEquals"),config,key)).isFalse();
    }

    @Test void nullVersionCleanupPreservesSameEtagAndExaminesTheNullSlotAfterVersioning() {
        var gateway=new S3ObjectGateway(clients);
        doReturn(GetBucketVersioningResponse.builder().build(),
                GetBucketVersioningResponse.builder().status(BucketVersioningStatus.ENABLED).build())
                .when(s3).getBucketVersioning(any(GetBucketVersioningRequest.class));
        var seen=new ArrayList<String>();
        doAnswer(call->{var r=call.getArgument(0,HeadObjectRequest.class); seen.add(r.versionId());
            return HeadObjectResponse.builder().contentLength(1L).eTag("reused").versionId(r.versionId()).build();
        }).when(s3).headObject(any(HeadObjectRequest.class));
        doReturn(DeleteObjectResponse.builder().build()).when(s3).deleteObject(any(DeleteObjectRequest.class));
        for(int i=0;i<2;i++) assertThatThrownBy(()->gateway.removePhysical(config,"key",null,"reused"))
                .isInstanceOf(S3ObjectGateway.UnprovenVersion.class);
        assertThat(seen).containsExactly(null,"null");
        verify(s3,never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test void immutableDeleteMustProveTheRecordedVersionIsAbsentEvenWhenCurrentIsAMarker() {
        var gateway=new S3ObjectGateway(clients);
        doReturn(HeadObjectResponse.builder().versionId("old").eTag("tag").contentLength(1L).build())
                .when(s3).headObject(any(HeadObjectRequest.class));
        doReturn(DeleteObjectResponse.builder().build()).when(s3).deleteObject(any(DeleteObjectRequest.class));
        doReturn(ListObjectVersionsResponse.builder().versions(ObjectVersion.builder().key("key").versionId("old").build())
                .deleteMarkers(DeleteMarkerEntry.builder().key("key").versionId("current-marker").isLatest(true).build()).build())
                .when(s3).listObjectVersions(any(ListObjectVersionsRequest.class));
        assertThatThrownBy(()->gateway.removePhysical(config,"key","old","tag")).isInstanceOf(S3ObjectGateway.UnprovenVersion.class);
        var sent=ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(s3).deleteObject(sent.capture());
        assertThat(sent.getValue().versionId()).isEqualTo("old");
    }

    @Test void plannedCopyWithInheritedMetadataCannotBeClaimedOrDeleted() {
        file.setSha256("a".repeat(64));file.setSizeBytes(1L);
        var metadata=Map.of("source-etag","dGFn","published-sha256",file.getSha256());
        doReturn(HeadObjectResponse.builder().contentLength(1L).eTag("same").versionId("successor").metadata(metadata).build())
                .when(s3).headObject(any(HeadObjectRequest.class));
        doReturn(ListMultipartUploadsResponse.builder().build()).when(s3).listMultipartUploads(any(ListMultipartUploadsRequest.class));
        doReturn(DeleteObjectResponse.builder().build()).when(s3).deleteObject(any(DeleteObjectRequest.class));
        var gateway=new S3ObjectGateway(clients);
        assertThatThrownBy(()->gateway.publishSnapshot(config,file,"source",null,"tag","copy",()->{}))
                .isInstanceOf(S3ObjectGateway.UnprovenVersion.class);
        assertThatThrownBy(()->gateway.removePlanned(config,file,"copy",null,null,"tag"))
                .isInstanceOf(S3ObjectGateway.UnprovenVersion.class);
        verify(s3,never()).deleteObject(any(DeleteObjectRequest.class));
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
    @Test void migrationCopyKeepsCustomPathNamespacesDistinct() throws Exception {
        var env=new MockEnvironment(); env.setActiveProfiles("local");
        String regional="https://s3.eu-west-1.amazonaws.com",first=regional+"/one",second=regional+"/two";
        var policy=new EndpointPolicy(first+","+second,false,env,host->new InetAddress[]{InetAddress.getByName("93.184.216.34")});
        var factory=new S3ClientFactory(new AwsCredentialCipher("",env),policy);
        try {
            var dest=new AwsStorageConfig(); dest.setRegion(config.getRegion()); dest.setBucket("target-bucket");
            config.setEndpoint(first); dest.setEndpoint(first);
            assertThatCode(()->factory.requireSharedS3Service(config,dest)).doesNotThrowAnyException();
            dest.setEndpoint(second);
            assertThatThrownBy(()->factory.requireSharedS3Service(config,dest)).isInstanceOf(StorageFailure.class);
        } finally { factory.close(); policy.close(); }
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
