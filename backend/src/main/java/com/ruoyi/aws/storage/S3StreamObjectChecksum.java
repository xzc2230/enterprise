package com.ruoyi.aws.storage;

import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.domain.FileObject;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Objects;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;

/** Independently hashes the exact observed object with memory independent of its size. */
final class S3StreamObjectChecksum {
    private static final long BUDGET_NANOS=Duration.ofMinutes(15).toNanos();
    private final S3ClientFactory clients;
    private final LongSupplier nanoTime;
    S3StreamObjectChecksum(S3ClientFactory clients){this(clients,System::nanoTime);}
    S3StreamObjectChecksum(S3ClientFactory clients,LongSupplier nanoTime){this.clients=clients;this.nanoTime=nanoTime;}

    String digest(AwsStorageConfig config,FileObject file,S3ObjectGateway.Identity expected,LongConsumer progress) {
        Long size=file.getSizeBytes();
        if(size==null || size<0 || expected==null || expected.length()!=size || expected.etag()==null || expected.etag().isBlank())
            throw new S3ObjectGateway.IntegrityFailure();
        Objects.requireNonNull(progress);
        long started=nanoTime.getAsLong();
        progress.accept(0);
        try(var s3=clients.create(config)) {
            checkBudget(started);
            var request=GetObjectRequest.builder().bucket(config.getBucket()).key(file.getObjectKey())
                    .versionId(expected.version()).ifMatch(expected.etag()).expectedBucketOwner(config.getVerifiedAccountId())
                    .overrideConfiguration(o->o.apiCallTimeout(Duration.ofSeconds(30)).apiCallAttemptTimeout(Duration.ofSeconds(30))).build();
            var stream=s3.getObject(request);
            boolean aborted=false;
            try(stream) {
              try {
                checkBudget(started);
                var response=stream.response();
                if(!Objects.equals(expected.version(),response.versionId()) || !expected.etag().equals(response.eTag())
                        || !Objects.equals(size,response.contentLength()) || !Objects.equals(expected.metadata(),response.metadata())
                        || !Objects.equals(expected.contentType(),response.contentType()))throw new S3ObjectGateway.IntegrityFailure();
                progress.accept(0);
                var hash=MessageDigest.getInstance("SHA-256");
                byte[] buffer=new byte[64*1024];long total=0;
                while(true) {
                    // The shared transport additionally bounds each blocking read by its six-second socket timeout.
                    checkBudget(started);
                    long remaining=size-total;
                    int limit=remaining>=buffer.length?buffer.length:(int)remaining+1;
                    int read=stream.read(buffer,0,limit);
                    checkBudget(started);
                    if(read<0)break;
                    if(read>remaining)throw new S3ObjectGateway.IntegrityFailure();
                    if(read==0)continue;
                    hash.update(buffer,0,read);total+=read;
                    progress.accept(total);
                }
                if(total!=size)throw new S3ObjectGateway.IntegrityFailure();
                progress.accept(total);
                checkBudget(started);
                return HexFormat.of().formatHex(hash.digest());
              }catch(IOException|RuntimeException|Error|java.security.NoSuchAlgorithmException failure) {
                aborted=true;
                try {stream.abort();}catch(RuntimeException|Error abortFailure){failure.addSuppressed(abortFailure);}
                if(failure instanceof IOException io)throw SdkClientException.create("Object checksum transport failed",io);
                if(failure instanceof RuntimeException runtime)throw runtime;
                if(failure instanceof Error error)throw error;
                throw new IllegalStateException("SHA-256 unavailable",failure);
              }
            }catch(IOException|RuntimeException|Error closeFailure){
                try {if(!aborted)stream.abort();}catch(RuntimeException|Error abortFailure){closeFailure.addSuppressed(abortFailure);}
                throw closeFailure;
            }
        }catch(IOException transport){throw SdkClientException.create("Object checksum transport failed",transport);}
    }

    private void checkBudget(long started) throws IOException {
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Object checksum interrupted");
        if(nanoTime.getAsLong()-started>=BUDGET_NANOS)throw new SocketTimeoutException("Object verification deadline exceeded");
    }
}
