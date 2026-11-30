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
    final List<String> written = new ArrayList<>();
    Consumer<String> beforePut = key -> {};
    Consumer<String> beforeList = key -> {};
    Consumer<String> beforeDelete = key -> {};
    boolean ambiguous, denyDelete, denyList;

    ProbeBucketFixture() {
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
            if (ambiguous) throw SdkClientException.create("response lost",new java.net.SocketTimeoutException());
            return PutObjectResponse.builder().versionId("acknowledged").eTag("probe-etag").build();
        });
        when(s3.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder().contentLength(1L)
                .versionId("acknowledged").eTag("probe-etag")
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
