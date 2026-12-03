package com.ruoyi.aws.storage;

import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.domain.FileObject;
import java.io.IOException;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;

/** Independent, bounded digest of the version observed after multipart completion. */
final class S3SmallObjectChecksum {
    static final long MAX_BYTES=8L*1024*1024;
    private final S3ClientFactory clients;
    S3SmallObjectChecksum(S3ClientFactory clients){this.clients=clients;}
    String digest(AwsStorageConfig config,FileObject file,S3ObjectGateway.Identity expected) {
        Long size=file.getSizeBytes();
        if(size==null || size>MAX_BYTES)return null;
        if(size<0 || expected==null || expected.length()!=size || expected.etag()==null)throw new S3ObjectGateway.IntegrityFailure();
        try(var s3=clients.create(config)) {
            var request=GetObjectRequest.builder().bucket(config.getBucket()).key(file.getObjectKey())
                    .versionId(expected.version()).ifMatch(expected.etag()).expectedBucketOwner(config.getVerifiedAccountId())
                    .overrideConfiguration(o->o.apiCallTimeout(Duration.ofSeconds(20)).apiCallAttemptTimeout(Duration.ofSeconds(10))).build();
            long deadline=System.nanoTime()+Duration.ofSeconds(20).toNanos();
            try(var stream=s3.getObject(request)) {
                try {
                    var response=stream.response();
                    if(!Objects.equals(expected.version(),response.versionId()) || !expected.etag().equals(response.eTag())
                            || !Objects.equals(size,response.contentLength()) || !Objects.equals(expected.metadata(),response.metadata())
                            || !Objects.equals(expected.contentType(),response.contentType()))throw new S3ObjectGateway.IntegrityFailure();
                    var hash=MessageDigest.getInstance("SHA-256");byte[] buffer=new byte[64*1024];long total=0;
                    while(true) {
                        // The transport also bounds each blocking read with its socket timeout.
                        if(System.nanoTime()>=deadline)throw new java.net.SocketTimeoutException("Small object verification deadline exceeded");
                        int read=stream.read(buffer,0,(int)Math.min(buffer.length,size-total+1));
                        if(read<0)break;
                        total+=read;if(total>size)throw new S3ObjectGateway.IntegrityFailure();
                        hash.update(buffer,0,read);
                    }
                    if(total!=size)throw new S3ObjectGateway.IntegrityFailure();
                    return HexFormat.of().formatHex(hash.digest());
                }catch(IOException|RuntimeException|java.security.NoSuchAlgorithmException failure){
                    stream.abort();
                    if(failure instanceof IOException io)throw SdkClientException.create("Small object checksum transport failed",io);
                    if(failure instanceof RuntimeException runtime)throw runtime;
                    throw new IllegalStateException("SHA-256 unavailable",failure);
                }
            }catch(IOException transport){throw SdkClientException.create("Small object checksum transport failed",transport);}
        }
    }
}
