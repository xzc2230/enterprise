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
    private final S3BatchChecksum checksums;
    private final TransactionTemplate transaction;

    AwsMultipartUploadService(UploadJournal journal,S3ObjectGateway s3,S3BatchChecksum checksums,PlatformTransactionManager manager) {
        this.journal=journal; this.s3=s3; this.checksums=checksums;
        this.transaction=new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
    private <T> T tx(Supplier<T> action) { return transaction.execute(t->action.get()); }
    private <T> T locked(long id,LoginUser user,Function<Session,T> action) {
        return tx(()->action.apply(journal.locked(id,user)));
    }
    public UploadInitiateResponse initiate(UploadInitiateRequest request,String key,LoginUser user) {
        long id=tx(()->journal.reserve(request,key,user));
        if (locked(id,user,s->s.stage().equals("CREATING"))) advance(id,user);
        return locked(id,user,s->{
            if (s.remote()==null) throw StorageFailure.unavailable();
            return new UploadInitiateResponse(s.file().getId(),Long.toString(id),UploadPolicy.PART_SIZE);
        });
    }

    public PartUrl sign(long id,Sign request,LoginUser user) {
        return locked(id,user,s->{
            if (!s.stage().equals("OPEN") || journal.expired(s)) throw StorageFailure.metadataConflict();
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
        record Command(long id,boolean first) {}
        Command command=locked(id,user,s->{
            boolean first=s.stage().equals("OPEN");
            if (first) {
                if (journal.expired(s)) throw StorageFailure.metadataConflict();
                if (!s.file().getSha256().equals(request.sha256()) || request.parts().size()!=UploadPolicy.count(s.file().getSizeBytes()))
                    throw StorageFailure.invalidMetadata();
                if (journal.signedCount(s)!=request.parts().size()) throw StorageFailure.invalidMetadata();
                for (int i=0;i<request.parts().size();i++) {
                    if (request.parts().get(i).partNumber()!=i+1) throw StorageFailure.invalidMetadata();
                }
            }
            return new Command(journal.command(s,"UPLOAD_CONFIRM",key,request,request.results()).getId(),first);
        });
        if (command.first()) advance(id,user);
        return locked(id,user,s->journal.saved(journal.receipt(command.id())));
    }

    public void abort(long id,List<Observation> reports,String key,LoginUser user) {
        long receipt=locked(id,user,s->journal.command(s,"UPLOAD_ABORT",key,reports,reports).getId());
        advance(id,user);
        locked(id,user,s->{
            if (journal.receipt(receipt).getStatus()!=com.ruoyi.aws.domain.AwsValues.TaskStatus.SUCCEEDED)
                throw StorageFailure.unavailable();
            return true;
        });
    }

    private record Claim(Session session,long version,Supplier<Session> lock) {}

    void recover(long id) {
        advance(()->journal.lockedForRecovery(id));
    }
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
                    String remote=s3.open(s.config(),s.file(),s.nonce());
                    commit(claim,current->{
                        current.result().put("remote",remote);
                        journal.state(current,"OPEN","SUCCEEDED",86400);
                    });
                }
                case "ABORTING" -> {
                    s3.abort(s.config(),s.file(),s.remote());
                    commit(claim,current->journal.finish(current,false,true,null));
                }
                case "CONFIRMING" -> confirm(claim);
                case "VERIFYING" -> verify(claim);
                case "CLEANUP" -> {
                    s3.cleanup(s.config(),s.file(),s.nonce(),s.remote());
                    commit(claim,current->journal.state(current,"FAILED","SUCCEEDED",0));
                }
                default -> throw new IllegalStateException("Unexpected upload phase");
            }
        } catch (S3ObjectGateway.IntegrityFailure failure) {
            commit(claim,current->journal.finish(current,false,false,null));
        } catch (SdkException | StorageFailure unavailable) {
            if (unavailable instanceof StorageFailure failure && failure.status().value()!=503) throw failure;
            commit(claim,current->journal.state(current,s.stage(),"RETRY",30));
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
        var cmd=journal.receipt(s.result().get("commandId").asLong());
        var body=journal.json.convertValue(journal.object(cmd.getPayload()),UploadCompleteRequest.class);
        Identity head=s3.complete(s.config(),s.file(),s.remote(),body.parts(),UploadPolicy.PART_SIZE);
        validate(s,head);
        if (head.fullSha256()!=null) {
            decide(claim,head,head.fullSha256());
            return;
        }
        commit(claim,current->{
            current.result().put("etag",head.etag()).put("version",head.version());
            journal.state(current,"VERIFYING","PENDING",0);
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
        String version=s.result().path("version").asText(null);
        Identity head=s3.head(s.config(),s.file(),version);
        validate(s,head);
        if (!Objects.equals(version,head.version()) || !s.result().path("etag").asText().equals(head.etag()))
            throw new S3ObjectGateway.IntegrityFailure();
        String job=s.result().path("jobId").asText(null);
        if (job==null) {
            String created=checksums.start(s.config(),s.file(),head,s.nonce());
            commit(claim,current->{
                current.result().put("jobId",created);
                journal.state(current,"VERIFYING","RETRY",15);
            });
            return;
        }
        String digest=checksums.poll(s.config(),s.file(),head,s.nonce(),job);
        if (digest==null) commit(claim,current->journal.state(current,"VERIFYING","RETRY",15));
        else decide(claim,head,digest);
    }
    private void decide(Claim claim,Identity head,String digest) {
        boolean matches=claim.session().file().getSha256().equals(digest);
        commit(claim,current->journal.finish(current,matches,false,head.etag()));
    }
}
