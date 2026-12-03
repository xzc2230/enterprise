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

class S3StreamObjectChecksumTest {
    final S3ClientFactory clients=mock(S3ClientFactory.class);
    final S3Client s3=mock(S3Client.class);
    final AwsStorageConfig config=new AwsStorageConfig();
    final FileObject file=new FileObject();
    final Map<String,String> metadata=Map.of("upload-session","nonce","sha256","untrusted-metadata");
    S3StreamObjectChecksumTest(){config.setBucket("bucket");config.setVerifiedAccountId("123456789012");file.setObjectKey("project/objects/id");file.setSizeBytes(3L);when(clients.create(config)).thenReturn(s3);}
    S3ObjectGateway.Identity head(){return new S3ObjectGateway.Identity("version-1","\"etag\"",3,"image/png",metadata,null);}
    GetObjectResponse.Builder response(){return GetObjectResponse.builder().versionId("version-1").eTag("\"etag\"").contentLength(3L).contentType("image/png").metadata(metadata);}
    void body(GetObjectResponse response,byte[] bytes){when(s3.getObject(any(GetObjectRequest.class))).thenReturn(new ResponseInputStream<>(response,AbortableInputStream.create(new ByteArrayInputStream(bytes))));}
    @Test void hashesActualPinnedVersionInsteadOfTrustingMetadata() {
        body(response().build(),new byte[]{97,98,99});
        assertThat(new S3StreamObjectChecksum(clients).digest(config,file,head(),ignored->{})).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        var request=org.mockito.ArgumentCaptor.forClass(GetObjectRequest.class);verify(s3).getObject(request.capture());
        assertThat(request.getValue().versionId()).isEqualTo("version-1");assertThat(request.getValue().ifMatch()).isEqualTo("\"etag\"");assertThat(request.getValue().expectedBucketOwner()).isEqualTo("123456789012");
        assertThat(request.getValue().overrideConfiguration().orElseThrow().apiCallAttemptTimeout()).contains(java.time.Duration.ofSeconds(30));
    }
    @Test void largeObjectsHashActualBodyWithBoundedReads() throws Exception {
        long size=8L*1024*1024+1;
        file.setSizeBytes(size);
        var largeHead=new S3ObjectGateway.Identity("version-1","\"etag\"",size,"image/png",metadata,null);
        var input=new InputStream(){
            long remaining=size;
            public int read(){if(remaining==0)return -1;remaining--;return 0;}
            public int read(byte[] target,int offset,int length){
                assertThat(length).isLessThanOrEqualTo(64*1024);
                if(remaining==0)return -1;
                int count=(int)Math.min(remaining,length);Arrays.fill(target,offset,offset+count,(byte)0);remaining-=count;return count;
            }
        };
        when(s3.getObject(any(GetObjectRequest.class))).thenReturn(new ResponseInputStream<>(response().contentLength(size).build(),AbortableInputStream.create(input)));
        var expected=java.security.MessageDigest.getInstance("SHA-256");
        byte[] chunk=new byte[1024];
        for(long remaining=size;remaining>0;remaining-=Math.min(chunk.length,remaining))expected.update(chunk,0,(int)Math.min(chunk.length,remaining));
        assertThat(new S3StreamObjectChecksum(clients).digest(config,file,largeHead,ignored->{})).isEqualTo(HexFormat.of().formatHex(expected.digest()));
    }
    @Test void rejectsTruncatedAndOversizedBodies() {
        for(byte[] bytes:List.of(new byte[]{97,98},new byte[]{97,98,99,100})){
            body(response().build(),bytes);assertThatThrownBy(()->new S3StreamObjectChecksum(clients).digest(config,file,head(),ignored->{})).isInstanceOf(S3ObjectGateway.IntegrityFailure.class);
        }
    }
    @Test void rejectsChangedVersionEtagMetadataAndLength() {
        for(var response:List.of(response().versionId("other").build(),response().eTag("other").build(),response().metadata(Map.of()).build(),response().contentLength(4L).build(),response().contentType("text/plain").build())){
            body(response,new byte[]{97,98,99});assertThatThrownBy(()->new S3StreamObjectChecksum(clients).digest(config,file,head(),ignored->{})).isInstanceOf(S3ObjectGateway.IntegrityFailure.class);
        }
    }

    @Test void reportsInitialAndFinalProgressAndEachBoundedChunk() {
        body(response().build(),new byte[]{97,98,99});
        var progress=new ArrayList<Long>();
        new S3StreamObjectChecksum(clients).digest(config,file,head(),progress::add);
        assertThat(progress).startsWith(0L).endsWith(3L).contains(3L);
    }
    @Test void abortsWhenProgressLosesLease() throws Exception {
        var stream=spy(new ResponseInputStream<>(response().build(),AbortableInputStream.create(new ByteArrayInputStream(new byte[]{97,98,99}))));
        when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream);
        var lostLease=new IllegalStateException("lease lost");
        assertThatThrownBy(()->new S3StreamObjectChecksum(clients).digest(config,file,head(),bytes->{if(bytes>0)throw lostLease;})).isSameAs(lostLease);
        var order=inOrder(stream);order.verify(stream).abort();order.verify(stream).close();
    }
    @Test void abortsWhenOverallDeadlineExpiresAfterRead() {
        var clock=new java.util.concurrent.atomic.AtomicLong();
        var input=new ByteArrayInputStream(new byte[]{97,98,99}){
            public synchronized int read(byte[] target,int offset,int length){clock.set(java.time.Duration.ofMinutes(15).toNanos());return super.read(target,offset,length);}
        };
        var stream=spy(new ResponseInputStream<>(response().build(),AbortableInputStream.create(input)));
        when(s3.getObject(any(GetObjectRequest.class))).thenReturn(stream);
        assertThatThrownBy(()->new S3StreamObjectChecksum(clients,clock::get).digest(config,file,head(),ignored->{})).isInstanceOf(software.amazon.awssdk.core.exception.SdkClientException.class).hasCauseInstanceOf(java.net.SocketTimeoutException.class);
        verify(stream).abort();
    }
    @Test void abortsWhenThreadInterruptedAfterOpeningResponse() {
        var stream=spy(new ResponseInputStream<>(response().build(),AbortableInputStream.create(new ByteArrayInputStream(new byte[]{97,98,99}))));
        when(s3.getObject(any(GetObjectRequest.class))).thenAnswer(call->{Thread.currentThread().interrupt();return stream;});
        try {
            assertThatThrownBy(()->new S3StreamObjectChecksum(clients).digest(config,file,head(),ignored->{})).isInstanceOf(software.amazon.awssdk.core.exception.SdkClientException.class).hasCauseInstanceOf(InterruptedIOException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();verify(stream,atLeastOnce()).abort();
        } finally {Thread.interrupted();}
    }
    @Test void emptyObjectHashesActualEmptyBody() {
        file.setSizeBytes(0L);body(response().contentLength(0L).build(),new byte[0]);
        var empty=new S3ObjectGateway.Identity("version-1","\"etag\"",0,"image/png",metadata,null);
        assertThat(new S3StreamObjectChecksum(clients).digest(config,file,empty,ignored->{})).isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    }
}
