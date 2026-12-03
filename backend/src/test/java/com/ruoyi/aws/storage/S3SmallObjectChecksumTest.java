package com.ruoyi.aws.storage;

import com.ruoyi.aws.domain.*;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class S3SmallObjectChecksumTest {
    final S3ClientFactory clients=mock(S3ClientFactory.class);
    final S3Client s3=mock(S3Client.class);
    final AwsStorageConfig config=new AwsStorageConfig();
    final FileObject file=new FileObject();
    final Map<String,String> metadata=Map.of("upload-session","nonce","sha256","untrusted-metadata");
    S3SmallObjectChecksumTest(){config.setBucket("bucket");config.setVerifiedAccountId("123456789012");file.setObjectKey("project/objects/id");file.setSizeBytes(3L);when(clients.create(config)).thenReturn(s3);}
    S3ObjectGateway.Identity head(){return new S3ObjectGateway.Identity("version-1","\"etag\"",3,"image/png",metadata,null);}
    GetObjectResponse.Builder response(){return GetObjectResponse.builder().versionId("version-1").eTag("\"etag\"").contentLength(3L).contentType("image/png").metadata(metadata);}
    void body(GetObjectResponse response,byte[] bytes){when(s3.getObject(any(GetObjectRequest.class))).thenReturn(new ResponseInputStream<>(response,AbortableInputStream.create(new ByteArrayInputStream(bytes))));}
    @Test void hashesActualPinnedVersionInsteadOfTrustingMetadata() {
        body(response().build(),new byte[]{97,98,99});
        assertThat(new S3SmallObjectChecksum(clients).digest(config,file,head())).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        var request=org.mockito.ArgumentCaptor.forClass(GetObjectRequest.class);verify(s3).getObject(request.capture());
        assertThat(request.getValue().versionId()).isEqualTo("version-1");assertThat(request.getValue().ifMatch()).isEqualTo("\"etag\"");assertThat(request.getValue().expectedBucketOwner()).isEqualTo("123456789012");
    }
    @Test void largeObjectsUseExistingBatchPathWithoutDownloading() {
        file.setSizeBytes(8L*1024*1024+1);
        assertThat(new S3SmallObjectChecksum(clients).digest(config,file,head())).isNull();verifyNoInteractions(s3);verifyNoInteractions(clients);
    }
    @Test void rejectsTruncatedAndOversizedBodies() {
        for(byte[] bytes:List.of(new byte[]{97,98},new byte[]{97,98,99,100})){
            body(response().build(),bytes);assertThatThrownBy(()->new S3SmallObjectChecksum(clients).digest(config,file,head())).isInstanceOf(S3ObjectGateway.IntegrityFailure.class);
        }
    }
    @Test void rejectsChangedVersionEtagMetadataAndLength() {
        for(var response:List.of(response().versionId("other").build(),response().eTag("other").build(),response().metadata(Map.of()).build(),response().contentLength(4L).build())){
            body(response,new byte[]{97,98,99});assertThatThrownBy(()->new S3SmallObjectChecksum(clients).digest(config,file,head())).isInstanceOf(S3ObjectGateway.IntegrityFailure.class);
        }
    }
}
