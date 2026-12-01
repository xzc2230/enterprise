package com.ruoyi.aws.controller;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.exception.SdkClientException;
import java.util.*;
import java.util.function.Consumer;
import static org.mockito.Mockito.*;

class ProbeBucketFixture {
    final S3Client s3 = mock(S3Client.class);
    final Map<String,List<String>> versions = new HashMap<>();
    final Map<String,List<String>> markers = new HashMap<>();
    final Map<String,String> probeNonces = new HashMap<>();
    final Map<String,String> uploads = new HashMap<>();
    final List<String> written = new ArrayList<>();
    Consumer<String> beforePut = key -> {};
    Consumer<String> beforeList = key -> {};
    Consumer<String> beforeDelete = key -> {};
    boolean literalNull;
    boolean ambiguous, denyDelete, denyList;

    private static S3Exception absentUpload() {
        return (S3Exception)S3Exception.builder().statusCode(404)
                .awsErrorDetails(software.amazon.awssdk.awscore.exception.AwsErrorDetails.builder().errorCode("NoSuchUpload").build()).build();
    }

    ProbeBucketFixture() {
        when(s3.getBucketVersioning(any(GetBucketVersioningRequest.class))).thenReturn(GetBucketVersioningResponse.builder().build());
        when(s3.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenAnswer(call->{
            var request=call.<GetBucketPolicyRequest>getArgument(0);
            var policy=java.nio.file.Files.readString(java.nio.file.Path.of("..","docker","aws","file-center-reserved-prefix-policy.json"))
                    .replace("YOUR_BUCKET",request.bucket()).replace("YOUR_PROJECT_ROOT","*")
                    .replace("YOUR_ACCOUNT_ID",request.expectedBucketOwner()).replace("YOUR_FILE_CENTER_USER_PATH","file-center");
            return GetBucketPolicyResponse.builder().policy(policy).build();
        });
        when(s3.listMultipartUploads(any(ListMultipartUploadsRequest.class))).thenAnswer(call->{
            var request=call.<ListMultipartUploadsRequest>getArgument(0);
            return ListMultipartUploadsResponse.builder().uploads(uploads.entrySet().stream().filter(e->e.getKey().startsWith(request.prefix()))
                    .map(e->MultipartUpload.builder().key(e.getKey()).uploadId(e.getValue()).build()).toList()).build();
        });
        when(s3.createMultipartUpload(any(CreateMultipartUploadRequest.class))).thenAnswer(call->{
            String id=UUID.randomUUID().toString();
            uploads.put(call.<CreateMultipartUploadRequest>getArgument(0).key(),id);
            return CreateMultipartUploadResponse.builder().uploadId(id).build();
        });
        when(s3.listParts(any(ListPartsRequest.class))).thenAnswer(call->{
            var request=call.<ListPartsRequest>getArgument(0);
            if (!request.uploadId().equals(uploads.get(request.key()))) throw absentUpload();
            return ListPartsResponse.builder().build();
        });
        when(s3.abortMultipartUpload(any(AbortMultipartUploadRequest.class))).thenAnswer(call->{
            var request=call.<AbortMultipartUploadRequest>getArgument(0);
            if (!uploads.remove(request.key(),request.uploadId())) throw absentUpload();
            return AbortMultipartUploadResponse.builder().build();
        });
        when(s3.listObjectVersions(any(ListObjectVersionsRequest.class))).thenAnswer(call -> {
            if (denyList) throw S3Exception.builder().statusCode(403).build();
            String key = call.<ListObjectVersionsRequest>getArgument(0).prefix();
            beforeList.accept(key);
            return ListObjectVersionsResponse.builder().isTruncated(false)
                    .versions(java.util.stream.Stream.concat(versions.getOrDefault(key,List.of()).stream().map(v ->
                            ObjectVersion.builder().key(key).versionId(v).build()),
                            java.util.stream.Stream.of(ObjectVersion.builder().key(key+"-unrelated").versionId("neighbor").build())).toList())
                    .deleteMarkers(markers.getOrDefault(key,List.of()).stream().map(v ->
                            DeleteMarkerEntry.builder().key(key).versionId(v).build()).toList()).build();
        });
        when(s3.putObject(any(PutObjectRequest.class),any(RequestBody.class))).thenAnswer(call -> {
            String key = call.<PutObjectRequest>getArgument(0).key();
            beforePut.accept(key);
            written.add(key);
            versions.put(key,new ArrayList<>(List.of("retried","acknowledged")));
            markers.put(key,new ArrayList<>(List.of("marker")));
            var metadata=call.<PutObjectRequest>getArgument(0).metadata();
            if (metadata.containsKey("cleanup-probe")) {
                versions.put(key,new ArrayList<>(List.of(literalNull?"null":"acknowledged")));
                markers.put(key,new ArrayList<>());
                probeNonces.put(key,metadata.get("cleanup-probe"));
            }
            if (ambiguous) throw SdkClientException.create("response lost",new java.net.SocketTimeoutException());
            return PutObjectResponse.builder().versionId(literalNull?null:"acknowledged").eTag("probe-etag").build();
        });
        when(s3.headObject(any(HeadObjectRequest.class))).thenAnswer(call->HeadObjectResponse.builder()
                .metadata(Map.of("cleanup-probe",probeNonces.getOrDefault(call.<HeadObjectRequest>getArgument(0).key(),"")) ).contentLength(1L)
                .versionId(literalNull?null:"acknowledged").eTag("probe-etag")
                .checksumSHA256("S/USLzRFVMU73i67jNK349FgCtYxw4Wl18ziPHeFRZo=").build());
        when(s3.deleteObject(any(DeleteObjectRequest.class))).thenAnswer(call -> {
            if (denyDelete) throw S3Exception.builder().statusCode(403).build();
            var req = call.<DeleteObjectRequest>getArgument(0);
            if(req.versionId()==null) throw new AssertionError("Must delete the specific version or marker");
            beforeDelete.accept(req.key());
            versions.get(req.key()).remove(req.versionId());
            markers.get(req.key()).remove(req.versionId());
            return DeleteObjectResponse.builder().build();
        });
    }
}
