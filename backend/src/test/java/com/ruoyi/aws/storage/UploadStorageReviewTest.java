package com.ruoyi.aws.storage;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.net.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.params.provider.Arguments;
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
import software.amazon.awssdk.services.s3.model.GetBucketPolicyResponse;
import software.amazon.awssdk.services.s3.model.GetBucketPolicyRequest;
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
    final BatchChecksumReceipts receipts=mock(BatchChecksumReceipts.class);
    final S3BatchChecksum batch=new S3BatchChecksum(clients,"role",receipts);
    final String reportRoot="merchant/m/project/p/.checksums/nonce-sts/reports";
    final String inputArn="arn:aws:s3:::bucket/merchant/m/project/p/.checksums/nonce-sts/manifest.csv";
    final String batchArn="arn:aws:iam::123456789012:role/role";
    private void submittedJob() {
        var saved=new BatchChecksumReceipts.Job("job",null,"bucket",config.getVerifiedAccountId(),batchArn,inputArn,null,"input",reportRoot,"arn:aws:iam::123456789012:user/team/FileCenter");
        when(receipts.read(file,config,"nonce-sts","JOB",BatchChecksumReceipts.Job.class)).thenReturn(saved);
        var description=JobDescriptor.builder().jobId("job").roleArn(batchArn).status(JobStatus.COMPLETE)
                .creationTime(java.time.Instant.EPOCH).terminationDate(java.time.Instant.now())
                .progressSummary(p->p.totalNumberOfTasks(1L).numberOfTasksSucceeded(1L))
                .operation(o->o.s3ComputeObjectChecksum(op->op.checksumAlgorithm("SHA256").checksumType("FULL_OBJECT")))
                .manifest(m->m.location(l->l.objectArn(inputArn).eTag("input")))
                .report(r->r.bucket("arn:aws:s3:::bucket").enabled(true).prefix(reportRoot).expectedBucketOwner(config.getVerifiedAccountId())
                        .reportScope(JobReportScope.ALL_TASKS)).build();
        doReturn(DescribeJobResponse.builder().job(description).build()).when(control).describeJob(any(DescribeJobRequest.class));
    }

    UploadStorageReviewTest() throws Exception {
        config.setBucket("bucket"); config.setRegion("eu-west-1"); config.setVerifiedAccountId("123456789012");
        when(clients.callerPrincipal(config)).thenReturn("arn:aws:iam::123456789012:user/team/FileCenter");
        config.setKmsKeyId("kms-key");
        file.setObjectKey("merchant/m/project/p/objects/a,+% 雪");
        when(clients.create(config)).thenReturn(s3);
        when(clients.batch(config)).thenReturn(control);
        doReturn(GetBucketVersioningResponse.builder().build()).when(s3).getBucketVersioning(any(GetBucketVersioningRequest.class));
        doReturn(GetBucketOwnershipControlsResponse.builder().ownershipControls(v->v.rules(r->r.objectOwnership(ObjectOwnership.BUCKET_OWNER_ENFORCED))).build())
                .when(s3).getBucketOwnershipControls(any(GetBucketOwnershipControlsRequest.class));
        String policy=java.nio.file.Files.readString(java.nio.file.Path.of("..","docker","aws","file-center-reserved-prefix-policy.json"))
                .replace("YOUR_BUCKET","bucket").replace("YOUR_PROJECT_ROOT","merchant/m/project/p")
                .replace("YOUR_ACCOUNT_ID",config.getVerifiedAccountId()).replace("user/YOUR_FILE_CENTER_USER_PATH","user/team/FileCenter").replace("YOUR_BATCH_CHECKSUM_ROLE","role");
        doReturn(GetBucketPolicyResponse.builder().policy(policy).build()).when(s3).getBucketPolicy(any(GetBucketPolicyRequest.class));
        doNothing().when(s3).close(); doNothing().when(control).close();
    }
    @Test void headWithDifferentReturnedEtagIsNotEvidenceOfTheRecordedMutableGeneration() {
        file.setEtag("previous");
        doReturn(HeadObjectResponse.builder().contentLength(3L).eTag("replacement").build()).when(s3).headObject(any(HeadObjectRequest.class));
        assertThat(new S3ObjectGateway(clients).recordedObjectExists(config,file)).isFalse();
        verify(s3,never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test void batchChecksEachConfigsStsIdentityBeforeItWritesAManifest() throws Exception {
        String template=java.nio.file.Files.readString(java.nio.file.Path.of("..","docker","aws","file-center-reserved-prefix-policy.json"));
        var other=new AwsStorageConfig();
        other.setBucket(config.getBucket()); other.setRegion(config.getRegion()); other.setVerifiedAccountId(config.getVerifiedAccountId());
        when(clients.create(other)).thenReturn(s3); when(clients.batch(other)).thenReturn(control);
        doAnswer(call->PutObjectResponse.builder().eTag(S3BatchChecksum.digest("MD5",call.<RequestBody>getArgument(1)
                .contentStreamProvider().newStream().readAllBytes())).build()).when(s3).putObject(any(PutObjectRequest.class),any(RequestBody.class));
        doReturn(CreateJobResponse.builder().jobId("job").build()).when(control).createJob(any(CreateJobRequest.class));
        var head=new S3ObjectGateway.Identity("v","tag",1,"app",Map.of(),null);
        for (var entry:Map.of(config,"user/team-a/service",other,"user/team-b/service").entrySet()) {
            String arn="arn:aws:iam::123456789012:"+entry.getValue();
            when(clients.callerPrincipal(entry.getKey())).thenReturn(arn);
            String policy=template.replace("YOUR_BUCKET","bucket").replace("YOUR_PROJECT_ROOT","merchant/m/project/p")
                    .replace("YOUR_ACCOUNT_ID","123456789012").replace("user/YOUR_FILE_CENTER_USER_PATH",entry.getValue())
                    .replace("YOUR_BATCH_CHECKSUM_ROLE","role");
            doReturn(GetBucketPolicyResponse.builder().policy(policy).build()).when(s3).getBucketPolicy(any(GetBucketPolicyRequest.class));
            assertThat(batch.start(entry.getKey(),file,head,"nonce")).isEqualTo("job");
            verify(receipts).seal(eq(file),eq(entry.getKey()),eq("nonce-sts"),eq("JOB"),argThat(value->
                    value instanceof BatchChecksumReceipts.Job stored && arn.equals(stored.servicePrincipal())));
            when(clients.callerPrincipal(entry.getKey())).thenReturn("arn:aws:iam::123456789012:user/unrelated");
            assertThatThrownBy(()->batch.start(entry.getKey(),file,head,"other")).isInstanceOf(S3ObjectGateway.UnprovenVersion.class);
        }
        verify(control,times(2)).createJob(any(CreateJobRequest.class));
    }

    static Stream<Arguments> iamUserArns() {
        String uri="arn:aws:iam::123456789012:user/";
        return Stream.of(
                Arguments.of(uri+"team!blue/uploader",true),
                Arguments.of(uri+"team!blue/finance:2026+/Uploader_1+=,.@-",true),
                Arguments.of(uri+"a".repeat(510)+"/"+"x".repeat(64),true),
                Arguments.of(uri+"a".repeat(511)+"/x",false),
                Arguments.of(uri+"x".repeat(65),false),
                Arguments.of(uri+"team/uploader!",false),
                Arguments.of(uri+"uploader/",false),
                Arguments.of(uri+"/name",false),
                Arguments.of(uri+"team red/uploader",false),
                Arguments.of(uri+"team"+(char)127+"/uploader",false),
                Arguments.of(uri+"team\\finance\"/uploader",true),
                Arguments.of(uri+"组织/uploader",false),
                Arguments.of("arn:aws:iam:us-east-1:123456789012:user/team!red/uploader",false),
                Arguments.of("arn:aws:iam::123456789011:user/team!red/uploader",false),
                Arguments.of("arn:aws-cn:iam::123456789012:user/team!red/uploader",false));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource("iamUserArns")
    void validatesIamPathAndLeafSeparatelyForStsAndOrdinaryPolicy(String arn,boolean accepted) throws Exception {
        String policy=java.nio.file.Files.readString(java.nio.file.Path.of("..","docker","aws","file-center-reserved-prefix-policy.json"))
                .replace("\"arn:aws:iam::YOUR_ACCOUNT_ID:user/YOUR_FILE_CENTER_USER_PATH\"",
                        new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(arn))
                .replace("YOUR_BUCKET","bucket").replace("YOUR_PROJECT_ROOT","merchant/m/project/p");
        var factory=mock(S3ClientFactory.class,CALLS_REAL_METHODS);
        doReturn(software.amazon.awssdk.services.sts.model.GetCallerIdentityResponse.builder()
                .account(config.getVerifiedAccountId()).arn(arn).build()).when(factory).callerIdentity(config,null);
        assertThat(ReservedPrefixPolicy.protects(policy,config,file.getObjectKey())).isEqualTo(accepted);
        if (accepted) assertThat(factory.callerPrincipal(config)).isEqualTo(arn);
        else assertThatThrownBy(()->factory.callerPrincipal(config)).isInstanceOf(S3ObjectGateway.UnprovenVersion.class);
    }

    @Test void literalIamPathMetacharactersRequireAnExactPolicyCondition() throws Exception {
        String path="team*?/${principal}/uploader",arn="arn:aws:iam::123456789012:user/"+path;
        var factory=mock(S3ClientFactory.class,CALLS_REAL_METHODS);
        doReturn(software.amazon.awssdk.services.sts.model.GetCallerIdentityResponse.builder()
                .account(config.getVerifiedAccountId()).arn(arn).build()).when(factory).callerIdentity(config,null);
        assertThat(factory.callerPrincipal(config)).isEqualTo(arn);
        String template=java.nio.file.Files.readString(java.nio.file.Path.of("..","docker","aws","file-center-reserved-prefix-policy.json"))
                .replace("YOUR_ACCOUNT_ID",config.getVerifiedAccountId()).replace("YOUR_BATCH_CHECKSUM_ROLE","role")
                .replace("YOUR_BUCKET","bucket").replace("YOUR_PROJECT_ROOT","merchant/m/project/p")
                .replace("YOUR_FILE_CENTER_USER_PATH",path);
        String wildcardOnly=template.replace("${principal}","team");
        doReturn(GetBucketPolicyResponse.builder().policy(wildcardOnly).build()).when(s3).getBucketPolicy(any(GetBucketPolicyRequest.class));
        assertThat(ReservedPrefixPolicy.protects(wildcardOnly,config,file.getObjectKey())).isFalse();
        assertThatThrownBy(()->ReservedPrefixPolicy.requireBatch(s3,config,"merchant/m/project/p",arn.replace("${principal}","team"),"role"))
                .isInstanceOf(S3ObjectGateway.UnprovenVersion.class);
        String exact=template.replace("ArnNotEquals","StringNotEquals").replace("${principal}","${$}{principal}");
        for (String policy:List.of(template,exact.replace("${$}{principal}","${principal}"),exact)) {
            doReturn(GetBucketPolicyResponse.builder().policy(policy).build()).when(s3).getBucketPolicy(any(GetBucketPolicyRequest.class));
            if (policy.equals(exact)) {
                assertThat(ReservedPrefixPolicy.protects(policy,config,file.getObjectKey())).isTrue();
                assertThat(ReservedPrefixPolicy.requireBatch(s3,config,"merchant/m/project/p",arn,"role")).isNull();
                assertThatThrownBy(()->ReservedPrefixPolicy.requireBatch(s3,config,"merchant/m/project/p",arn.replace("team","TEAM"),"role"))
                        .isInstanceOf(S3ObjectGateway.UnprovenVersion.class);
            } else {
                assertThat(ReservedPrefixPolicy.protects(policy,config,file.getObjectKey())).isFalse();
                assertThatThrownBy(()->ReservedPrefixPolicy.requireBatch(s3,config,"merchant/m/project/p",arn,"role")).isInstanceOf(S3ObjectGateway.UnprovenVersion.class);
            }
        }
    }

    @Test void stsIdentityMustBeAnIamUserFromTheVerifiedAccountAndPartition() {
        var factory=mock(S3ClientFactory.class,CALLS_REAL_METHODS);
        String account=config.getVerifiedAccountId(),prefix="arn:aws:iam::"+account+":";
        var identity=software.amazon.awssdk.services.sts.model.GetCallerIdentityResponse.builder().account(account);
        for(String arn:List.of(prefix+"role/service",prefix+"root","arn:aws:sts::"+account+":assumed-role/role/session",
                "arn:aws-cn:iam::"+account+":user/path/name","arn:aws:iam::000000000000:user/path/name")) {
            doReturn(identity.arn(arn).build()).when(factory).callerIdentity(config,null);
            assertThatThrownBy(()->factory.callerPrincipal(config)).isInstanceOf(S3ObjectGateway.UnprovenVersion.class);
        }
        doReturn(identity.arn(prefix+"user/path/name").account("000000000000").build()).when(factory).callerIdentity(config,null);
        assertThatThrownBy(()->factory.callerPrincipal(config)).isInstanceOf(S3ObjectGateway.UnprovenVersion.class);
        doReturn(identity.account(account).arn(prefix+"user/path/name").build()).when(factory).callerIdentity(config,null);
        assertThat(factory.callerPrincipal(config)).isEqualTo(prefix+"user/path/name");
    }

    @Test void pollingAJobRejectsAPolicyReassignedToAnotherVerifiedConfigIdentity() throws Exception {
        submittedJob();
        when(clients.callerPrincipal(config)).thenReturn("arn:aws:iam::123456789012:user/other");
        String policy=java.nio.file.Files.readString(java.nio.file.Path.of("..","docker","aws","file-center-reserved-prefix-policy.json"))
                .replace("YOUR_BUCKET","bucket").replace("YOUR_PROJECT_ROOT","merchant/m/project/p")
                .replace("YOUR_ACCOUNT_ID",config.getVerifiedAccountId()).replace("user/YOUR_FILE_CENTER_USER_PATH","user/other")
                .replace("YOUR_BATCH_CHECKSUM_ROLE","role");
        doReturn(GetBucketPolicyResponse.builder().policy(policy).build()).when(s3).getBucketPolicy(any(GetBucketPolicyRequest.class));
        assertThatThrownBy(()->batch.poll(config,file,new S3ObjectGateway.Identity("v","tag",1,"app",Map.of(),null),"nonce","job"))
                .isInstanceOf(S3ObjectGateway.UnprovenVersion.class);
        verify(control,never()).describeJob(any(DescribeJobRequest.class));
    }

    @Test void manualManifestEncodesTheObjectAndUsesSseS3AndASingleVersionedJob() throws Exception {
        doAnswer(call->PutObjectResponse.builder().eTag(S3BatchChecksum.digest("MD5",call.<RequestBody>getArgument(1)
                .contentStreamProvider().newStream().readAllBytes())).build()).when(s3).putObject(any(PutObjectRequest.class),any(RequestBody.class));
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
        assertThat(created.getValue().clientRequestToken()).isEqualTo("nonce-sts");
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(longs={1L,5242880L,5242881L})
    void rangeHeaderRespectsTheMinimumCopySourceSize(long size) throws Exception {
        file.setSizeBytes(size); file.setSha256("a".repeat(64)); file.setContentType("application/json");
        String key="merchant/m/project/p/.file-center/published/file/"+UUID.randomUUID()+"/"+file.getSha256();
        String policy=java.nio.file.Files.readString(java.nio.file.Path.of("..","docker","aws","file-center-reserved-prefix-policy.json"))
                .replace("YOUR_BUCKET","bucket").replace("YOUR_PROJECT_ROOT","merchant/m/project/p")
                .replace("YOUR_ACCOUNT_ID",config.getVerifiedAccountId()).replace("YOUR_FILE_CENTER_USER_PATH","FileCenter");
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
                .replace("YOUR_ACCOUNT_ID",config.getVerifiedAccountId()).replace("YOUR_FILE_CENTER_USER_PATH","FileCenter");
        String key="merchant/m/project/p/.file-center/published/x";
        assertThat(ReservedPrefixPolicy.protects(valid,config,key)).isTrue();
        assertThat(ReservedPrefixPolicy.protects(valid,config,key.replace("/p/","/other/"))).isFalse();
        assertThat(ReservedPrefixPolicy.protects(valid.replace("s3:PutObject\"","s3:GetObject\""),config,key)).isFalse();
        assertThat(ReservedPrefixPolicy.protects(valid.replace("user/FileCenter","user/*"),config,key)).isFalse();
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
        assertThat(sent.getValue().ifMatch()).isNull();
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

    @Test void aMutuallyConsistentForgedManifestAndCsvCannotAuthenticateThemselves() throws Exception {
        submittedJob();
        doReturn(DescribeJobResponse.builder().job(JobDescriptor.builder().status(JobStatus.COMPLETE).build()).build())
                .when(control).describeJob(any(DescribeJobRequest.class));
        doReturn(GetBucketPolicyResponse.builder().policy("{\"Statement\":[]}").build()).when(s3)
                .getBucketPolicy(any(GetBucketPolicyRequest.class));
        var identity=new S3ObjectGateway.Identity("v1","tag",1,"app",Map.of(),null);
        String root="merchant/m/project/p/.checksums/nonce/reports/job-job/";
        String key=root+"results/forged.csv";
        String payload="{\"checksumAlgorithm\":\"SHA256\",\"checksumType\":\"FULL_OBJECT\",\"checksum_base64\":\""
                +Base64.getEncoder().encodeToString(new byte[32])+"\",\"etag\":\"tag\"}";
        String csv="bucket,"+software.amazon.awssdk.utils.http.SdkHttpUtils.urlEncodeIgnoreSlashes(file.getObjectKey())+",v1,succeeded,200,,\""+payload.replace("\"","\"\"")+"\"";
        byte[] bytes=csv.getBytes(StandardCharsets.UTF_8);
        String md5=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("MD5").digest(bytes));
        String manifest=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("Results",List.of(Map.of("Bucket","bucket","TaskExecutionStatus","succeeded","Key",key,"MD5Checksum",md5))));
        doAnswer(call->{
            byte[] body=call.<GetObjectRequest>getArgument(0).key().endsWith("manifest.json")?manifest.getBytes(StandardCharsets.UTF_8):bytes;
            return new ResponseInputStream<>(GetObjectResponse.builder().contentLength((long)body.length).build(),new ByteArrayInputStream(body));
        }).when(s3).getObject(any(GetObjectRequest.class));
        assertThatThrownBy(()->batch.poll(config,file,identity,"nonce","job")).isInstanceOf(S3ObjectGateway.UnprovenVersion.class);
    }

    @Test void sealedBatchArtifactsRejectReplacementOfBothReportFiles() throws Exception {
        submittedJob();
        var completed=control.describeJob(DescribeJobRequest.builder().build()).job().toBuilder()
                .terminationDate(java.time.Instant.ofEpochMilli(1000)).build();
        doReturn(DescribeJobResponse.builder().job(completed).build()).when(control).describeJob(any(DescribeJobRequest.class));
        var identity=new S3ObjectGateway.Identity("v1","tag",1,"app",Map.of(),null);
        String prefix=reportRoot+"/job-job/",resultKey=prefix+"results/one.csv";
        var content=new HashMap<String,byte[]>();
        Consumer<String> replace=digest->{
            String payload="{\"checksumAlgorithm\":\"SHA256\",\"checksumType\":\"FULL_OBJECT\",\"checksum_base64\":\""
                    +Base64.getEncoder().encodeToString(HexFormat.of().parseHex(digest))+"\",\"etag\":\"tag\"}";
            var csv=("bucket,"+software.amazon.awssdk.utils.http.SdkHttpUtils.urlEncodeIgnoreSlashes(file.getObjectKey())
                    +",v1,succeeded,200,,\""+payload.replace("\"","\"\"")+"\"").getBytes(StandardCharsets.UTF_8);
            content.put(resultKey,csv);
            var report=new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(Map.of("Format","Report_CSV_20180820","Results",List.of(Map.of(
                    "Bucket","bucket","TaskExecutionStatus","succeeded","Key",resultKey,"MD5Checksum",S3BatchChecksum.digest("MD5",csv)))));
            content.put(prefix+"manifest.json",report.toString().getBytes(StandardCharsets.UTF_8));
        };
        var sealed=new HashMap<String,BatchChecksumReceipts.Artifact>();
        when(receipts.read(eq(file),eq(config),eq("nonce-sts"),anyString(),eq(BatchChecksumReceipts.Artifact.class)))
                .thenAnswer(call->sealed.get(call.<String>getArgument(3)));
        doAnswer(call->{sealed.putIfAbsent(call.getArgument(3),call.getArgument(4));return null;})
                .when(receipts).seal(eq(file),eq(config),eq("nonce-sts"),anyString(),any(BatchChecksumReceipts.Artifact.class));
        doAnswer(call->{String key=call.<HeadObjectRequest>getArgument(0).key();
            return HeadObjectResponse.builder().eTag("opaque-etag").lastModified(java.time.Instant.ofEpochMilli(2000))
                    .contentLength((long)content.get(key).length).serverSideEncryption(ServerSideEncryption.AES256).build();
        }).when(s3).headObject(any(HeadObjectRequest.class));
        doAnswer(call->ListObjectVersionsResponse.builder().versions(ObjectVersion.builder()
                .key(call.<ListObjectVersionsRequest>getArgument(0).prefix()).versionId("null").eTag("opaque-etag").build(),
                ObjectVersion.builder().key(call.<ListObjectVersionsRequest>getArgument(0).prefix()).versionId("prior-manifest").eTag("prior-etag").build()).build())
                .when(s3).listObjectVersions(any(ListObjectVersionsRequest.class));
        doAnswer(call->{var request=call.<GetObjectRequest>getArgument(0);
            assertThat(request.ifMatch()).isEqualTo("opaque-etag");
            assertThat(request.expectedBucketOwner()).isEqualTo(config.getVerifiedAccountId());
            byte[] bytes=content.get(request.key());
            return new ResponseInputStream<>(GetObjectResponse.builder().eTag("opaque-etag").contentLength((long)bytes.length).build(),new ByteArrayInputStream(bytes));
        }).when(s3).getObject(any(GetObjectRequest.class));
        replace.accept("00".repeat(32));
        assertThat(batch.poll(config,file,identity,"nonce","job")).isEqualTo("00".repeat(32));
        assertThat(sealed).containsOnlyKeys("MANIFEST","CSV");
        replace.accept("11".repeat(32));
        assertThatThrownBy(()->batch.poll(config,file,identity,"nonce","job")).isInstanceOf(S3ObjectGateway.UnprovenVersion.class);
    }

    @Test void interruptedReportReadIsRetryable() {
        submittedJob();
        var pinned=new BatchChecksumReceipts.Artifact(reportRoot+"/job-job/manifest.json",null,"report-tag",32L,2000L,"sha");
        when(receipts.read(file,config,"nonce-sts","MANIFEST",BatchChecksumReceipts.Artifact.class)).thenReturn(pinned);
        doReturn(HeadObjectResponse.builder().eTag("report-tag").lastModified(java.time.Instant.ofEpochMilli(2000)).contentLength(32L)
                .serverSideEncryption(ServerSideEncryption.AES256).build()).when(s3).headObject(any(HeadObjectRequest.class));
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
