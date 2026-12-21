package com.ruoyi.aws.service;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.AwsValues.FileStatus;
import com.ruoyi.aws.dto.*;
import com.ruoyi.aws.dto.UploadCompleteRequest.*;
import com.ruoyi.aws.storage.*;
import com.ruoyi.aws.storage.S3ObjectGateway.Identity;
import com.ruoyi.aws.service.UploadJournal.Session;
import java.time.*;
import java.util.*;
import java.util.function.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.core.exception.SdkException;

@Service
public class AwsMultipartUploadService {
    public record PartUrl(int partNumber,String url,Instant expiresAt,String attemptId) {}
    private final UploadJournal journal;
    private final S3ObjectGateway s3;
    private final UploadVerificationExecutor verificationWorker;
    private static final long INLINE_VERIFICATION_LIMIT=8L*1024*1024;
    private static final Duration PUT_LIFETIME=Duration.ofMinutes(5);
    private final TransactionTemplate transaction;
    private final PublicationLocations locations;

    AwsMultipartUploadService(UploadJournal journal,S3ObjectGateway s3,UploadVerificationExecutor verificationWorker,PlatformTransactionManager manager,PublicationLocations locations) {
        this.locations=locations;
        this.journal=journal; this.s3=s3; this.verificationWorker=verificationWorker;
        this.transaction=new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
    private <T> T tx(Supplier<T> action) { return transaction.execute(t->action.get()); }
    private <T> T locked(long id,LoginUser user,Function<Session,T> action) {
        return tx(()->action.apply(journal.locked(id,user)));
    }
    public UploadInitiateResponse initiate(UploadInitiateRequest request,String key,LoginUser user) {
        record Initiation(UploadJournal.Reservation reservation,Claim claim) {}
        var initiation=tx(()->{
            var reserved=journal.reserve(request,key,user);
            if (reserved.skippedFileId()!=null) return new Initiation(reserved,null);
            // Claim before committing the new reservation so recovery cannot race the initiating request.
            Supplier<Session> lock=()->journal.locked(reserved.taskId(),user);
            var session=lock.get();
            var claim=session.stage().equals("CREATING") && journal.claim(session)
                    ? new Claim(session,session.task().getClaimVersion()+1,lock) : null;
            return new Initiation(reserved,claim);
        });
        var reserved=initiation.reservation();
        if (reserved.skippedFileId()!=null)
            return new UploadInitiateResponse(reserved.skippedFileId(),null,0,"SKIPPED",null);
        long id=reserved.taskId();
        if (initiation.claim()!=null) advance(initiation.claim());
        return locked(id,user,s->{
            if (s.result().path("nameConflict").asBoolean()) throw StorageFailure.uploadNameExists();
            if (s.file().getStatus()==FileStatus.FAILED && s.remote()==null) throw StorageFailure.uploadFailed();
            if (s.directPut()) {
                if (!s.stage().equals("OPEN") || s.rotated()) throw StorageFailure.metadataConflict();
                Duration lifetime=Duration.between(Instant.now(),Instant.ofEpochSecond(s.result().path("putExpiresAt").asLong()));
                if (lifetime.toSeconds()<1) throw StorageFailure.metadataConflict();
                try {
                    var signed=s3.signPut(s.config(),s.file(),s.nonce(),lifetime);
                    return new UploadInitiateResponse(s.file().getId(),Long.toString(id),0,"PUT",
                            new UploadInitiateResponse.Put(signed.url(),signed.headers()));
                } catch (SdkException failure) { throw StorageFailure.unavailable(); }
            }
            if (s.remote()==null) throw StorageFailure.unavailable();
            return new UploadInitiateResponse(s.file().getId(),Long.toString(id),UploadPolicy.PART_SIZE);
        });
    }

    public PartUrl sign(long id,Sign request,LoginUser user) {
        return locked(id,user,s->{
            if (!s.stage().equals("OPEN") || journal.expired(s) || s.directPut()) throw StorageFailure.metadataConflict();
            long size=UploadPolicy.size(s.file().getSizeBytes(),request.partNumber());
            journal.observe(s,request.results());
            String attempt=UUID.randomUUID().toString();
            S3ObjectGateway.Signed signed;
            try { signed=s3.sign(s.config(),s.file(),s.remote(),request.partNumber(),size); }
            catch (SdkException e) { throw StorageFailure.unavailable(); }
            journal.attempt(s,request.partNumber(),attempt,null);
            journal.touch(s);
            return new PartUrl(request.partNumber(),signed.url(),signed.expiresAt(),attempt);
        });
    }

    public FileView complete(long id,UploadCompleteRequest request,String key,LoginUser user) {
        var previous=tx(()->journal.confirmation(id,user,key,request));
        if (previous!=null) {
            var saved=journal.saved(previous);if(saved.status()==FileStatus.UPLOADING)recoverAsync(id);return saved;
        }
        record Command(long id,boolean first) {}
        Command command=locked(id,user,s->{
            boolean first=s.stage().equals("OPEN");
            if (first) {
                if (journal.expired(s)) throw StorageFailure.metadataConflict();
                int partCount=s.directPut()?0:UploadPolicy.count(s.file().getSizeBytes());
                if (!s.file().getSha256().equals(request.sha256()) || request.parts().size()!=partCount)
                    throw StorageFailure.invalidMetadata();
                if (journal.signedCount(s)!=request.parts().size()) throw StorageFailure.invalidMetadata();
                for (int i=0;i<request.parts().size();i++) {
                    if (request.parts().get(i).partNumber()!=i+1) throw StorageFailure.invalidMetadata();
                }
            }
            return new Command(journal.command(s,"UPLOAD_CONFIRM",key,request,request.results()).getId(),first);
        });
        if (command.first()) advance(id,user);
        var saved=tx(()->journal.saved(journal.confirmation(id,user,key,request)));
        if(saved.status()==FileStatus.UPLOADING)recoverAsync(id);
        return saved;
    }

    public void abort(long id,List<Observation> reports,String key,LoginUser user) {
        long receipt=locked(id,user,s->journal.command(s,"UPLOAD_ABORT",key,reports,reports).getId());
        advance(id,user);
        locked(id,user,s->{
            var status=journal.receipt(receipt).getStatus();
            if (status==com.ruoyi.aws.domain.AwsValues.TaskStatus.ALERT) throw StorageFailure.uploadFailed();
            if (status!=com.ruoyi.aws.domain.AwsValues.TaskStatus.SUCCEEDED)
                throw StorageFailure.unavailable();
            return true;
        });
    }

    public void abortFile(long fileId,String key,LoginUser user) {
        abort(journal.taskForFile(fileId,user),List.of(),key,user);
    }

    private record Claim(Session session,long version,Supplier<Session> lock) {}

    void recover(long id) {
        advance(()->journal.lockedForRecovery(id));
    }
    void recoverAsync(long id) { verificationWorker.submit(id,()->recover(id)); }
    void advance(long id,LoginUser user) {
        advance(()->journal.locked(id,user));
    }
    private void advance(Supplier<Session> lock) {
        Claim claim=tx(()->{
            var s=lock.get();
            if (journal.expired(s)) journal.state(s,"ABORTING","PENDING",0);
            if (!journal.claim(s)) return null;
            return new Claim(s,s.task().getClaimVersion()+1,lock);
        });
        if (claim==null) return;
        advance(claim);
    }

    private void advance(Claim claim) {
        var s=claim.session();
        try {
            if (s.rotated() && !Set.of("ABORTING","CLEANUP").contains(s.stage())) {
                if (s.stage().equals("CREATING")) {
                    s3.abort(s.config(),s.file(),s.remote());
                    commit(claim,current->journal.finish(current,false,true,null));
                } else commit(claim,current->journal.finish(current,false,false,null));
                return;
            }
            switch (s.stage()) {
                case "CREATING" -> {
                    if (journal.object(s.task().getPayload()).path("preferPut").asBoolean() && s3.supportsDirectPut(s.config())) {
                        commit(claim,current->{
                            current.result().put("putExpiresAt",Instant.now().plus(PUT_LIFETIME).getEpochSecond());
                            journal.state(current,"OPEN","SUCCEEDED",900);
                        });
                        return;
                    }
                    String remote=s3.open(s.config(),s.file(),s.nonce());
                    commit(claim,current->{
                        current.result().put("remote",remote);
                        journal.state(current,"OPEN","SUCCEEDED",86400);
                    });
                }
                case "ABORTING" -> {
                    if (!s.directPut()) s3.abort(s.config(),s.file(),s.remote());
                    commit(claim,current->journal.finish(current,false,true,null));
                }
                case "CONFIRMING" -> confirm(claim);
                case "VERIFYING" -> verify(claim);
                case "CLEANUP" -> {
                    locations.removeFailedSnapshots(s3,s.config(),s.file());
                    s3.cleanup(s.config(),s.file(),s.nonce(),s.remote(),s.result().path("completionWitness").asBoolean() ? s.result().path("version").asText(null) : null);
                    commit(claim,current->journal.state(current,"FAILED",current.result().path("dependencyAlert").asBoolean()?"ALERT":"SUCCEEDED",0));
                }
                default -> throw new IllegalStateException("Unexpected upload phase");
            }
        } catch (S3ObjectGateway.NameExists occupied) {
            commit(claim,current->{
                current.result().put("nameConflict",true);
                journal.finish(current,false,true,null);
            });
        } catch (S3ObjectGateway.UnprovenVersion uncertain) {
            commit(claim,journal::unprovenVersion);
        } catch (S3ObjectGateway.IntegrityFailure failure) {
            commit(claim,current->journal.finish(current,false,false,null));
        } catch (S3ObjectGateway.UnsupportedChecksum unsupported) {
            commit(claim,current->journal.dependencyFailure(current,true));
        } catch (SdkException failure) {
            boolean permanent=false;
            if (failure instanceof software.amazon.awssdk.core.exception.SdkServiceException response) {
                int status=response.statusCode();
                String code=response instanceof software.amazon.awssdk.awscore.exception.AwsServiceException aws && aws.awsErrorDetails()!=null
                        ? aws.awsErrorDetails().errorCode() : null;
                boolean retryCode=code!=null && Set.of("RequestTimeout","RequestTimeoutException","SlowDown","InternalError",
                        "ServiceUnavailable","OperationAborted","PriorRequestNotComplete").contains(code);
                permanent=!retryCode && status>=400 && status<500 && status!=408 && status!=409 && status!=429 && !response.isThrottlingException();
            }
            boolean terminal=permanent;
            commit(claim,current->journal.dependencyFailure(current,terminal));
        } catch (StorageFailure failure) {
            if (failure.status().value()!=503 && failure.status().value()!=400) throw failure;
            commit(claim,current->journal.dependencyFailure(current,failure.status().value()==400));
        }
    }
    private void commit(Claim claim,Consumer<Session> action) {
        tx(()->{
            var s=claim.lock().get();
            journal.fence(s,claim.version());
            action.accept(s);
            return true;
        });
    }

    private void confirm(Claim claim) {
        Session s=claim.session();
        if (s.directPut()) {
            confirmDirectPut(claim);
            return;
        }
        var cmd=journal.receipt(s.result().get("commandId").asLong());
        var body=journal.confirmationBody(cmd);
        Identity head;
        var raw=s.result().path("nativeResponse");
        if (s.result().path("completionWitness").asBoolean()) {
            head=s3.head(s.config(),s.file(),s.result().path("version").asText(null));
            if (head==null || !s.result().path("etag").asText().equals(head.etag())) throw new S3ObjectGateway.UnprovenVersion();
        } else {
            if (raw.isObject()) {
                String version=raw.path("version").asText(null);
                head=s3.head(s.config(),s.file(),version);
                if (head==null || !Objects.equals(version,head.version()) || !raw.path("etag").asText().equals(head.etag()))
                    throw new S3ObjectGateway.UnprovenVersion();
                s3.abort(s.config(),s.file(),s.remote());
            } else head=s3.complete(s.config(),s.file(),s.remote(),body.parts(),UploadPolicy.PART_SIZE,receipt->tx(()->{
                journal.captureNativeResponse(s,claim.version(),receipt);
                return true;
            }));
            if (head!=null && s.nonce().equals(head.metadata().get("upload-session")))
                commit(claim,current->journal.rememberVersion(current,head));
        }
        validate(s,head);
        String digest=head.fullSha256();
        String method=digest!=null?"S3_NATIVE":"STREAM_SHA256";
        commit(claim,current->journal.verification(current,method));
        if(digest==null && s.file().getSizeBytes()<=INLINE_VERIFICATION_LIMIT)digest=stream(claim,head);
        if (digest!=null) {
            decide(claim,head,digest);
            return;
        }
        commit(claim,current->{
            current.result().put("etag",head.etag()).put("version",head.version());
            journal.verificationProgress(current,0);
            journal.state(current,"VERIFYING","PENDING",0);
        });
    }

    private void confirmDirectPut(Claim claim) {
        Session session=claim.session();
        Identity head=s3.head(session.config(),session.file(),null);
        if (head!=null && !session.nonce().equals(head.metadata().get("upload-session")))
            throw new S3ObjectGateway.NameExists();
        validate(session,head);
        if (!S3ObjectGateway.immutableVersion(head.version()) || !session.file().getSha256().equals(head.fullSha256()))
            throw new S3ObjectGateway.IntegrityFailure();
        commit(claim,current->{
            journal.verification(current,"S3_NATIVE");
            // Pin the checked version for reads. HEAD alone is not a write receipt for destructive cleanup.
            current.result().put("version",head.version()).put("etag",head.etag());
            journal.finish(current,!current.rotated(),false,head.etag());
        });
    }
    private static void validate(Session s,Identity head) {
        if (head==null || head.etag()==null || head.etag().isBlank() || head.length()!=s.file().getSizeBytes()
                || !s.nonce().equals(head.metadata().get("upload-session"))
                || !s.file().getSha256().equals(head.metadata().get("sha256")) || !s.file().getContentType().equals(head.contentType()))
            throw new S3ObjectGateway.IntegrityFailure();
    }
    private void verify(Claim claim) {
        Session s=claim.session();
        if (!s.result().path("completionWitness").asBoolean()) throw new S3ObjectGateway.UnprovenVersion();
        String version=s.result().path("version").asText(null);
        Identity head=s3.head(s.config(),s.file(),version);
        validate(s,head);
        if (!Objects.equals(version,head.version()) || !s.result().path("etag").asText().equals(head.etag()))
            throw new S3ObjectGateway.IntegrityFailure();
        commit(claim,current->journal.verification(current,"STREAM_SHA256"));
        decide(claim,head,stream(claim,head));
    }
    private String stream(Claim claim,Identity head) {
        var session=claim.session();
        var last=new java.util.concurrent.atomic.AtomicLong(System.nanoTime());
        long total=session.file().getSizeBytes();
        LongConsumer heartbeat=bytes->{
            long now=System.nanoTime();
            if(bytes==0||bytes==total||now-last.get()>=Duration.ofSeconds(10).toNanos()) {
                commit(claim,current->{journal.renew(current,claim.version());journal.verificationProgress(current,bytes);});
                last.set(now);
            }
        };
        heartbeat.accept(0);
        String digest=s3.streamObjectSha256(session.config(),session.file(),head,heartbeat);
        if(digest==null)throw new S3ObjectGateway.UnsupportedChecksum();
        heartbeat.accept(total);
        return digest;
    }
    private void decide(Claim claim,Identity head,String digest) {
        boolean matches=claim.session().file().getSha256().equals(digest);
        if (matches) {
            Session s=claim.session();
            Identity current=s3.head(s.config(),s.file(),null);
            validate(s,current);
            if (!Objects.equals(head.version(),current.version()) || !head.etag().equals(current.etag()))
                throw new S3ObjectGateway.IntegrityFailure();
        }
        if (matches && !S3ObjectGateway.immutableVersion(head.version())) {
            var s=claim.session();
            var planned=tx(()->{
                var current=claim.lock().get();
                journal.renew(current,claim.version());
                return locations.plan(current.file(),current.config().getId(),PublicationLocations.Purpose.UPLOAD,current.id(),claim.version(),
                        current.file().getObjectKey(),head.version(),head.etag(),null);
            });
            var copy=locations.publish(s3,s.config(),s.file(),planned,()->commit(claim,current->journal.renew(current,claim.version())));
            commit(claim,current->{
                locations.ready(planned,copy);
                current.result().put("publishedKey",copy.key()).put("publishedVersion",copy.version());
                journal.finish(current,!current.rotated(),false,copy.etag());
            });
        } else commit(claim,current->journal.finish(current,matches && !current.rotated(),false,head.etag()));
    }
}
