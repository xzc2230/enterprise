package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.*;
import com.ruoyi.aws.dto.*;
import com.ruoyi.aws.dto.UploadCompleteRequest.*;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.time.*;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;

import static com.ruoyi.aws.domain.AwsValues.*;
import static com.ruoyi.aws.service.MetadataAccess.*;

@Component
class UploadJournal {
    record Session(FileOperationTask task,StorageProject project,AwsStorageConfig config,FileObject file,ObjectNode result,boolean rotated) {
        String stage() { return result.path("stage").asText(); }
        String remote() { return result.path("remote").asText(null); }
        String nonce() { return result.path("nonce").asText(); }
        boolean directPut() { return result.has("putExpiresAt"); }
        long id() { return task.getId(); }
    }
    record Reservation(long taskId, Long skippedFileId) {}
    private final MetadataAccess db;
    private final AwsStorageConfigMapper configs;
    final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final UploadPolicy policy;
    private final FolderStoragePaths storagePaths;

    UploadJournal(MetadataAccess db,AwsStorageConfigMapper configs,JdbcTemplate jdbc,ObjectMapper json,UploadPolicy policy,
                  FolderStoragePaths storagePaths) {
        this.db=db; this.configs=configs; this.jdbc=jdbc; this.json=json; this.policy=policy;
        this.storagePaths=storagePaths;
    }
    UploadCompleteRequest confirmationBody(FileOperationTask task) {
        return json.convertValue(object(task.getPayload()),UploadCompleteRequest.class);
    }
    ObjectNode object(String value) {
        try { return (ObjectNode)json.readTree(value); }
        catch (Exception e) { throw new IllegalStateException("Invalid stored upload receipt",e); }
    }
    String encoded(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    static String subject(LoginUser user) { return "user:"+user.userId(); }
    long taskForFile(long fileId,LoginUser user) {
        if (fileId < 1) throw StorageFailure.invalidMetadata();
        var tasks=jdbc.queryForList("""
                SELECT t.id FROM tb_file_operation_task t JOIN tb_file_object f
                  ON f.id=t.business_id AND f.project_id=t.project_id
                WHERE f.id=? AND f.status='UPLOADING' AND t.task_type='UPLOAD_INIT'
                  AND t.subject_id=? ORDER BY t.id DESC LIMIT 1
                """,Long.class,fileId,subject(user));
        if (tasks.isEmpty()) throw StorageFailure.missing();
        return tasks.getFirst();
    }
    private static String keyHash(String key) {
        if (key==null || key.isBlank() || key.length()>128) throw StorageFailure.invalidMetadata();
        return hash(key);
    }
    private FileOperationTask replay(long project,String subject,String op,String key,String requestHash) {
        var task = db.tasks.selectByIdentity(subject,project,op,keyHash(key));
        if (task!=null && !task.getPayloadHash().equals(requestHash)) throw StorageFailure.metadataConflict();
        return task;
    }
    private FileOperationTask task(StorageProject project,String actor,String op,String key,long file,String requestHash,String payload) {
        var t=new FileOperationTask();
        t.setProjectId(project.getId()); t.setMerchantNo(project.getMerchantNo()); t.setSubjectId(actor);
        t.setTaskType(op); t.setOperation(op); t.setKeyHash(keyHash(key)); t.setPayloadHash(requestHash);
        t.setBusinessId(file); t.setPayload(payload); t.setCreatedBy(actor); t.setStatus(TaskStatus.PENDING);
        return t;
    }
    Reservation reserve(UploadInitiateRequest r,String key,LoginUser user) {
        StorageProject project=db.access.requireWritable(r.projectId(),user);
        String actor=subject(user), requestHash=hash(encoded(r));
        var existing=replay(project.getId(),actor,"UPLOAD_INIT",key,requestHash);
        if (existing!=null) return reservation(existing);
        String ext=policy.validate(r);
        var folder=db.target(project.getId(),r.folderId());
        var config=configs.selectByIdForUpdate(project.getStorageConfigId());
        if (config.getStatus()!=EnabledStatus.ENABLED) throw StorageFailure.conflict();
        Long retryFileId=r.retryFileId();
        boolean directory=Boolean.TRUE.equals(r.directoryUpload()) && r.replaceFileId()==null;
        if (directory) {
            var available=jdbc.query("""
                    SELECT id,sha256,size_bytes FROM tb_file_object WHERE project_id=? AND folder_id=?
                      AND BINARY display_name=BINARY ? AND status='AVAILABLE'
                    """,(rs,row)->new AvailableFile(rs.getLong(1),rs.getString(2),rs.getLong(3)),
                    project.getId(),folder.getId(),r.displayName());
            if (!available.isEmpty()) {
                var match=available.stream().filter(f->r.sha256().equals(f.sha256()) && r.sizeBytes()==f.size()).findFirst()
                        .orElseThrow(StorageFailure::uploadNameExists);
                var skipped=task(project,actor,"UPLOAD_INIT",key,match.id(),requestHash,"{}");
                skipped.setTaskType("UPLOAD_SKIP");
                skipped.setStatus(TaskStatus.SUCCEEDED);
                changed(db.tasks.insert(skipped));
                return reservation(skipped);
            }
            if (retryFileId==null) {
                var failed=jdbc.queryForList("""
                        SELECT f.id FROM tb_file_object f WHERE f.project_id=? AND f.folder_id=?
                          AND BINARY f.display_name=BINARY ? AND f.sha256=? AND f.size_bytes=?
                          AND f.status='FAILED' AND f.failure_kind='UPLOAD' AND f.failed_dismissed_at IS NULL
                          AND NOT EXISTS (SELECT 1 FROM tb_version_release_file r WHERE r.file_id=f.id AND r.active)
                        ORDER BY f.id DESC LIMIT 1
                        """,Long.class,project.getId(),folder.getId(),r.displayName(),r.sha256(),r.sizeBytes());
                if (!failed.isEmpty()) retryFileId=failed.getFirst();
            }
        }
        if (retryFileId!=null) {
            var failed=db.files.selectByIdForUpdate(retryFileId);
            if (failed==null || !Objects.equals(failed.getProjectId(),project.getId())) throw StorageFailure.metadataMissing();
            if (failed.getFolderId()!=r.folderId() || failed.getStatus()!=FileStatus.FAILED
                    || failed.getFailureKind()!=FailureKind.UPLOAD || referenced(failed.getId())
                    || !jdbc.queryForObject("SELECT failed_dismissed_at IS NULL FROM tb_file_object WHERE id=?",Boolean.class,failed.getId()))
                throw StorageFailure.metadataConflict();
        }
        FileObject replacement=null;
        if (r.replaceFileId()!=null) {
            replacement=db.files.selectByIdForUpdate(r.replaceFileId());
            if (replacement==null || !Objects.equals(replacement.getProjectId(),project.getId())) throw StorageFailure.metadataMissing();
            if (replacement.getFolderId()!=r.folderId() || replacement.getStatus()!=FileStatus.AVAILABLE
                    || replacement.getOrigin()!=FileOrigin.S3 || replacement.getContentType()==null || !replacement.getContentType().startsWith("image/")
                    || !replacement.getContentType().equals(r.contentType()) || !replacement.getDisplayName().equals(r.displayName())
                    || !Objects.equals(replacement.getExtension(),ext) || referenced(replacement.getId())) throw StorageFailure.metadataConflict();
        }
        var f=new FileObject();
        f.setCreatedBy(actor); f.setProjectId(project.getId()); f.setFolderId(r.folderId());
        f.setStorageConfigId(config.getId()); f.setDisplayName(r.displayName()); f.setExtension(ext);
        if (replacement!=null) f.setDisplayName("图片更新-"+UUID.randomUUID()+"."+ext);
        String prefix=storagePaths.prefix(project.getId(),folder);
        String objectKey=FolderStoragePaths.fullKey(project,prefix+r.displayName());
        boolean keyInUse=Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM tb_file_object
                    WHERE storage_config_id=? AND object_key=? AND storage_key_slot=1)
                """,Boolean.class,config.getId(),objectKey));
        if (keyInUse) {
            if (replacement==null && retryFileId==null) throw StorageFailure.uploadNameExists();
            // Preserve the previous object's identity for retries, recycling and version-pinned downloads.
            objectKey=FolderStoragePaths.fullKey(project,prefix+".file-center-versions/"+UUID.randomUUID()+"/"+r.displayName());
        }
        f.setObjectKey(objectKey);
        f.setOrigin(FileOrigin.S3); f.setContentType(r.contentType()); f.setSizeBytes(r.sizeBytes());
        f.setSha256(r.sha256()); f.setMd5(r.md5()); f.setStatus(FileStatus.UPLOADING);
        try {
            changed(db.files.insert(f));
        } catch (DuplicateKeyException duplicate) {
            throw StorageFailure.uploadNameExists();
        }
        var pin=json.createObjectNode().put("bindingVersion",project.getBindingVersion())
                .put("storageConfigId",config.getId()).put("configVersion",config.getConfigVersion()).put("routeVersion",route(config)).put("destination",destination(config)).put("objectKey",f.getObjectKey());
        if (replacement!=null) pin.put("replaceFileId",replacement.getId()).put("replaceName",replacement.getDisplayName())
                .put("replaceKey",replacement.getObjectKey()).put("replaceSha256",replacement.getSha256());
        if (retryFileId!=null) pin.put("retryFileId",retryFileId);
        if (directory && r.sizeBytes()<=UploadPolicy.DIRECT_PUT_LIMIT) pin.put("preferPut",true);
        var t=task(project,actor,"UPLOAD_INIT",key,f.getId(),requestHash,pin.toString());
        t.setResult(json.createObjectNode().put("stage","CREATING").put("nonce",UUID.randomUUID().toString()).toString());
        changed(db.tasks.insert(t));
        return reservation(t);
    }

    private record AvailableFile(long id,String sha256,long size) {}

    private static Reservation reservation(FileOperationTask task) {
        return new Reservation(task.getId(),"UPLOAD_SKIP".equals(task.getTaskType()) ? task.getBusinessId() : null);
    }

    private boolean referenced(long file) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM tb_version_release_file WHERE file_id=? AND active",Long.class,file)>0;
    }

    private boolean replaceImage(Session s) {
        var pin=object(s.task.getPayload());
        if (!pin.has("replaceFileId")) return true;
        var old=db.files.selectByIdForUpdate(pin.path("replaceFileId").asLong());
        if (old==null || !Objects.equals(old.getProjectId(),s.project.getId()) || !Objects.equals(old.getFolderId(),s.file.getFolderId())
                || old.getStatus()!=FileStatus.AVAILABLE || referenced(old.getId())
                || !Objects.equals(old.getDisplayName(),pin.path("replaceName").asText())
                || !Objects.equals(old.getObjectKey(),pin.path("replaceKey").asText())
                || !Objects.equals(old.getSha256(),pin.path("replaceSha256").asText(null))) return false;
        // Recovery workers have no browser SecurityContext. The upload's durable subject
        // authorizes this command; the project/file locks and reference check fence the switch.
        String actor=s.task.getSubjectId(),payload="{\"id\":"+old.getId()+"}";
        var batch=task(s.project,actor,"RECYCLE_FILE","replace-upload-"+s.id(),old.getId(),hash(payload),payload);
        batch.setTaskType("RECYCLE");batch.setStatus(TaskStatus.SUCCEEDED);batch.setResult(payload);
        var now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);batch.setOccurredAt(now);
        changed(db.tasks.insert(batch));
        changed(db.files.recycle(s.project.getId(),old.getId(),batch.getId(),now,now.plus(30,java.time.temporal.ChronoUnit.DAYS),actor));
        return true;
    }

    private long route(AwsStorageConfig c) {
        return jdbc.queryForObject("SELECT route_version FROM tb_aws_storage_config WHERE id=?",Long.class,c.getId());
    }
    private String destination(AwsStorageConfig c) {
        return hash(encoded(Arrays.asList(c.getId(),c.getProvider(),c.getRegion(),c.getBucket(),c.getEndpoint(),
                c.getPathStyleAccess(),c.getKmsKeyId(),c.getVerifiedAccountId())));
    }
    Session locked(long id,LoginUser user) {
        var hint=owned(id,user);
        return pinned(id,db.access.requireWritable(hint.getProjectId(),user),hint,false);
    }

    FileOperationTask confirmation(long id,LoginUser user,String key,UploadCompleteRequest body) {
        var hint=owned(id,user);
        db.access.requireReadable(hint.getProjectId(),user);
        return replay(hint.getProjectId(),hint.getSubjectId(),"UPLOAD_CONFIRM",key,hash(id+"\n"+encoded(body)));
    }

    private FileOperationTask owned(long id,LoginUser user) {
        var hint=db.tasks.selectById(id);
        if (hint==null || !"UPLOAD_INIT".equals(hint.getTaskType()) || !subject(user).equals(hint.getSubjectId()))
            throw StorageFailure.metadataMissing();
        return hint;
    }

    Session lockedForRecovery(long id) {
        var project=db.access.requireWritable(id);
        return pinned(id,project,db.tasks.selectById(id),true);
    }

    private Session pinned(long id,StorageProject project,FileOperationTask hint,boolean recovery) {
        var f=db.files.selectByIdForUpdate(hint.getBusinessId());
        // All session and receipt writes take the project lock first.
        var t=db.tasks.selectById(id);
        var pin=object(t.getPayload());
        long original=originalConfig(pin,project,f);
        var c=configs.selectByIdForUpdate(original);
        if (c==null) throw StorageFailure.projectConflict();
        boolean rotated=pin.path("routeVersion").asLong()!=route(c) || !Objects.equals(project.getStorageConfigId(),original)
                || pin.path("bindingVersion").asLong()!=project.getBindingVersion() || !Objects.equals(f.getStorageConfigId(),original);
        if (c.getStatus()!=EnabledStatus.ENABLED || (rotated && !recovery) || !destination(c).equals(pin.path("destination").asText())
                || !f.getObjectKey().equals(pin.path("objectKey").asText())) throw StorageFailure.projectConflict();
        return new Session(t,project,c,f,object(t.getResult()),rotated);
    }
    private long originalConfig(ObjectNode pin,StorageProject project,FileObject file) {
        if (pin.has("storageConfigId")) return pin.get("storageConfigId").longValue();
        // Pre-pin sessions can recover the original config from a committed migration receipt.
        long binding=pin.get("bindingVersion").longValue();
        if (binding==project.getBindingVersion()) return file.getStorageConfigId();
        var sources=jdbc.queryForList("""
                SELECT DISTINCT CAST(COALESCE(payload->>'$.sourceStorageConfigId',payload->>'$.sourceConfigId') AS SIGNED)
                FROM tb_file_operation_task WHERE project_id=? AND task_type='STORAGE_MIGRATE'
                AND result->>'$.switched'='true' AND CAST(payload->>'$.bindingVersion' AS SIGNED)=?
                """,Long.class,project.getId(),binding);
        if (sources.size()!=1 || sources.getFirst()==null) throw StorageFailure.projectConflict();
        return sources.getFirst();
    }
    boolean claim(Session s) {
        return jdbc.update("""
                UPDATE tb_file_operation_task SET status='RUNNING',claim_version=claim_version+1,attempts=attempts+1,
                    lease_until=CURRENT_TIMESTAMP(6)+INTERVAL 5 MINUTE
                WHERE id=? AND (status<>'RETRY' OR COALESCE(result->>'$.consecutiveFailures',0)=0 OR next_retry_at<=CURRENT_TIMESTAMP(6))
                AND (status IN ('PENDING','RETRY') OR (status='RUNNING' AND lease_until<=CURRENT_TIMESTAMP(6)))
                """,s.id())==1;
    }
    void state(Session s,String stage,String status,long delaySeconds) {
        s.result.remove("consecutiveFailures");
        if(!stage.equals(s.stage()))s.result.put("phaseUpdatedAt",java.time.Instant.now().toString());
        persist(s,stage,status,delaySeconds);
    }
    void verification(Session s,String method) {
        if(!s.result.hasNonNull("verificationStartedAt"))s.result.put("verificationStartedAt",java.time.Instant.now().toString());
        s.result.put("verificationMethod",method);
        if("STREAM_SHA256".equals(method) && s.result.hasNonNull("jobId")) {
            s.result.set("legacyJobId",s.result.get("jobId"));s.result.remove("jobId");
        }
        changed(jdbc.update("UPDATE tb_file_operation_task SET result=? WHERE id=?",s.result.toString(),s.id()));
    }
    void verificationProgress(Session s,long verified) {
        long total=s.file().getSizeBytes();
        if(verified<0||verified>total)throw new com.ruoyi.aws.storage.S3ObjectGateway.IntegrityFailure();
        s.result.put("verifiedBytes",verified).put("verificationTotalBytes",total);
        changed(jdbc.update("UPDATE tb_file_operation_task SET result=? WHERE id=?",s.result.toString(),s.id()));
    }
    private void persist(Session s,String stage,String status,long delaySeconds) {
        s.result.put("stage",stage);
        changed(jdbc.update("""
                UPDATE tb_file_operation_task SET result=?,status=?,lease_until=NULL,
                next_retry_at=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(6)) WHERE id=?
                """,s.result.toString(),status,delaySeconds,s.id()));
    }
    void captureNativeResponse(Session s,long generation,com.ruoyi.aws.storage.S3ObjectGateway.Publication response) {
        if (!s.file().getObjectKey().equals(response.key()) || response.etag()==null) throw new com.ruoyi.aws.storage.S3ObjectGateway.UnprovenVersion();
        var receipt=json.createObjectNode().put("key",response.key()).put("version",response.version()).put("etag",response.etag())
                .put("storageConfigId",s.config().getId()).put("generation",generation).put("remote",s.remote());
        int written=jdbc.update("""
                UPDATE tb_file_operation_task SET result=JSON_SET(result,'$.nativeResponse',CAST(? AS JSON))
                WHERE id=? AND BINARY (result->>'$.nonce')=BINARY ? AND BINARY (result->>'$.remote')=BINARY ?
                  AND result->'$.nativeResponse' IS NULL
                """,receipt.toString(),s.id(),s.nonce(),s.remote());
        if (written==0) {
            var existing=object(db.tasks.selectById(s.id()).getResult()).path("nativeResponse");
            if (!response.key().equals(existing.path("key").asText()) || !response.etag().equals(existing.path("etag").asText())
                    || !java.util.Objects.equals(response.version(),existing.path("version").asText(null))) throw StorageFailure.metadataConflict();
        }
    }

    void rememberVersion(Session s,com.ruoyi.aws.storage.S3ObjectGateway.Identity head) {
        s.result.put("completionWitness",true).put("version",head.version()).put("etag",head.etag());
        if (head.modifiedAt()!=null) s.result.put("providerLastModified",head.modifiedAt().toString());
        changed(jdbc.update("UPDATE tb_file_operation_task SET result=? WHERE id=?",s.result.toString(),s.id()));
    }

    void unprovenVersion(Session s) {
        if (s.file.getStatus()==FileStatus.UPLOADING) finish(s,false,false,null);
        state(s,"MANUAL_REVIEW","ALERT",0);
        jdbc.update("UPDATE tb_file_operation_task SET error_summary='ORIGINAL_VERSION_UNPROVEN' WHERE id=?",s.id());
        org.slf4j.LoggerFactory.getLogger(UploadJournal.class).warn("Original S3 version requires review for upload {}",s.id());
    }

    void dependencyFailure(Session s,boolean permanent) {
        int failures=s.result.path("consecutiveFailures").asInt()+1;
        s.result.put("consecutiveFailures",failures);
        String reason=permanent?"UPLOAD_DEPENDENCY_REJECTED":"UPLOAD_DEPENDENCY_RETRY";
        if (permanent || failures>=10) {
            s.result.put("dependencyAlert",true);
            reason=permanent?"UPLOAD_DEPENDENCY_REJECTED":"UPLOAD_RETRY_EXHAUSTED";
            if (s.stage().equals("CLEANUP")) state(s,"CLEANUP","ALERT",0);
            else finish(s,false,false,null);
        } else {
            long backoff=Math.min(3600,30L << (failures-1));
            persist(s,s.stage(),"RETRY",backoff);
        }
        jdbc.update("UPDATE tb_file_operation_task SET error_summary=? WHERE id=?",reason,s.id());
        if (permanent || failures>=10) {
            long command=s.result.path("commandId").asLong();
            if (command!=0) jdbc.update("""
                    UPDATE tb_file_operation_task SET error_summary=?,attempts=GREATEST(attempts,?)
                    WHERE id=? AND status='ALERT'
                    """,reason,failures,command);
            org.slf4j.LoggerFactory.getLogger(UploadJournal.class).warn("Upload task {} phase {} needs attention ({})",
                    s.id(),s.stage(),reason);
        }
    }
    void renew(Session s,long claim) {
        if (s.rotated() || jdbc.update("""
                UPDATE tb_file_operation_task SET lease_until=CURRENT_TIMESTAMP(6)+INTERVAL 5 MINUTE
                WHERE id=? AND status='RUNNING' AND claim_version=? AND lease_until>CURRENT_TIMESTAMP(6)
                """,s.id(),claim)!=1) throw StorageFailure.metadataConflict();
    }
    void fence(Session s,long claim) {
        if (!jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM tb_file_operation_task WHERE id=? AND status='RUNNING'
                    AND claim_version=? AND lease_until>CURRENT_TIMESTAMP(6))
                """,Boolean.class,s.id(),claim)) throw StorageFailure.metadataConflict();
    }
    record BlockedMigration(long project,long id,long generation) {}
    List<BlockedMigration> expiredUploadFreezes() {
        return jdbc.query("""
                SELECT m.project_id,m.id,m.claim_version FROM tb_file_operation_task m JOIN tb_storage_project p ON p.id=m.project_id
                WHERE m.task_type='STORAGE_MIGRATE' AND m.status='RUNNING' AND m.lease_until<=CURRENT_TIMESTAMP(6)
                AND (COALESCE(m.result->>'$.switched','false')='false' AND m.result->>'$.verified'='true'
                     OR m.result->>'$.switched'='true' AND p.binding_version=CAST(m.payload->>'$.bindingVersion' AS UNSIGNED)+1
                     AND p.storage_config_id=CAST(COALESCE(m.payload->>'$.targetStorageConfigId',m.payload->>'$.targetConfigId') AS UNSIGNED))
                AND EXISTS(SELECT 1 FROM tb_file_operation_task u WHERE u.project_id=m.project_id AND u.task_type='UPLOAD_INIT'
                    AND u.operation='UPLOAD_INIT' AND COALESCE(u.result->>'$.stage','') NOT IN ('AVAILABLE','ABORTED','FAILED','MANUAL_REVIEW'))
                ORDER BY m.lease_until,m.id LIMIT 32
                """,(row,n)->new BlockedMigration(row.getLong(1),row.getLong(2),row.getLong(3)));
    }

    @org.springframework.transaction.annotation.Transactional
    void repairUploadFreeze(BlockedMigration migration) {
        jdbc.queryForList("SELECT id FROM tb_storage_project WHERE id=? FOR UPDATE",Long.class,migration.project());
        db.tasks.reconcileExpiredUploadFreeze(migration.project(),migration.id(),migration.generation());
    }

    List<Long> due(long cursor,java.time.Instant cutoff) {
        return jdbc.queryForList("""
                SELECT id FROM tb_file_operation_task WHERE task_type='UPLOAD_INIT' AND id>? AND (
                    (status IN ('PENDING','RETRY') AND COALESCE(next_retry_at,occurred_at)<=CURRENT_TIMESTAMP(6))
                    OR (status='RUNNING' AND lease_until<=CURRENT_TIMESTAMP(6))
                    OR (result->>'$.stage'='OPEN' AND next_retry_at<=CURRENT_TIMESTAMP(6)
                        AND next_retry_at<=TIMESTAMPADD(DAY,1,FROM_UNIXTIME(?))))
                ORDER BY id LIMIT 32
                """,Long.class,cursor,MaintenanceJournal.epoch(cutoff));
    }
    boolean expired(Session s) {
        return "OPEN".equals(s.stage()) && jdbc.queryForObject(
                "SELECT next_retry_at<=CURRENT_TIMESTAMP(6) FROM tb_file_operation_task WHERE id=?",Boolean.class,s.id());
    }
    void touch(Session s) {
        changed(jdbc.update("UPDATE tb_file_operation_task SET next_retry_at=CURRENT_TIMESTAMP(6)+INTERVAL 1 DAY WHERE id=?",s.id()));
    }
    FileOperationTask command(Session s,String op,String key,Object body,List<Observation> results) {
        String digest=hash(s.id()+"\n"+encoded(body));
        String actor=s.task.getSubjectId();
        var existing=replay(s.project.getId(),actor,op,key,digest);
        if (existing!=null) return existing;
        if (!s.stage().equals("OPEN")) throw StorageFailure.metadataConflict();
        observe(s,results);
        var t=task(s.project,actor,op,key,s.file.getId(),digest,encoded(body));
        t.setResult(json.createObjectNode().set("file",json.valueToTree(FileView.of(s.file))).toString());
        changed(db.tasks.insert(t));
        s.result.put("commandId",t.getId());
        state(s,op.equals("UPLOAD_CONFIRM")?"CONFIRMING":"ABORTING","PENDING",0);
        return t;
    }
    int signedCount(Session s) {
        return jdbc.queryForObject("""
                SELECT COUNT(DISTINCT part_number) FROM tb_file_operation_task WHERE project_id=? AND upload_session_hash=? AND part_number>0
                """,Integer.class,s.project.getId(),hash(s.nonce()));
    }
    void attempt(Session s,int part,String attempt,String outcome) {
        var t=task(s.project,s.task.getSubjectId(),"UPLOAD_EVENT",attempt,s.file.getId(),hash(attempt),"{}");
        t.setUploadSessionHash(hash(s.nonce())); t.setPartNumber(part); t.setAttemptId(attempt);
        t.setStatus(TaskStatus.SUCCEEDED);
        if (outcome!=null) t.setResult(json.createObjectNode().put("outcome",outcome).toString());
        changed(db.tasks.insert(t));
    }
    void observe(Session s,List<Observation> reports) {
        var unique=new LinkedHashMap<String,Observation>();
        for (var report:reports) {
            var previous=unique.putIfAbsent(report.attemptId(),report);
            if (previous!=null && !previous.equals(report)) throw StorageFailure.metadataConflict();
        }
        for (var report:unique.values()) {
            var t=db.tasks.selectByIdentity(s.task.getSubjectId(),s.project.getId(),"UPLOAD_EVENT",hash(report.attemptId()));
            if (t==null || !Objects.equals(t.getBusinessId(),s.file.getId()) || !Objects.equals(t.getPartNumber(),report.partNumber()))
                throw StorageFailure.invalidMetadata();
            String result=json.createObjectNode().put("outcome",report.outcome()).toString();
            if (t.getResult()==null) changed(jdbc.update("UPDATE tb_file_operation_task SET result=?,occurred_at=CURRENT_TIMESTAMP(6) WHERE id=?",result,t.getId()));
            else if (!object(t.getResult()).path("outcome").asText().equals(report.outcome())) throw StorageFailure.metadataConflict();
        }
    }
    FileOperationTask receipt(long id) { return db.tasks.selectById(id); }

    void finish(Session s,boolean success,boolean aborted,String etag) {
        long project=s.project.getId(), file=s.file.getId();
        String actor=s.task.getSubjectId();
        if (success && !replaceImage(s)) success=false;
        if (success) changed(db.files.confirmVerifiedUpload(project,file,etag,s.result.path("publishedVersion").asText(s.result.path("version").asText(null)),s.result.path("publishedKey").asText(null),s.result.path("etag").asText(etag),s.result.path("version").asText(null),actor));
        else changed(db.files.markFailed(project,file,FailureKind.UPLOAD,actor));
        var pin=object(s.task.getPayload());
        if (success && pin.has("replaceFileId")) {
            var updated=db.files.selectByIdForUpdate(file);
            updated.setDisplayName(pin.path("replaceName").asText());updated.setUpdatedBy(actor);
            changed(db.files.update(updated));
        }
        if (success && pin.has("retryFileId")) {
            // Keep the failed upload journal available to its cleanup worker. Only dismiss its list entry.
            var failed=db.files.selectByIdForUpdate(pin.path("retryFileId").asLong());
            if (failed!=null && Objects.equals(failed.getProjectId(),project) && failed.getStatus()==FileStatus.FAILED
                    && failed.getFailureKind()==FailureKind.UPLOAD && !referenced(failed.getId()))
                changed(db.files.dismissFailed(project,failed.getId(),actor));
        }
        var saved=FileView.of(db.files.selectByIdForUpdate(file));
        ObjectNode result=json.createObjectNode(); result.set("file",json.valueToTree(saved));
        if (!success && !aborted) result.put("code","UPLOAD_FAILED");
        if (s.result.path("nameConflict").asBoolean()) result.put("reason","UPLOAD_NAME_EXISTS");
        long commandId=s.result.path("commandId").asLong();
        if (commandId!=0) {
            changed(jdbc.update("UPDATE tb_file_operation_task SET status=?,result=? WHERE id=?",
                    success || aborted ? "SUCCEEDED":"ALERT",result.toString(),commandId));
            if ("UPLOAD_CONFIRM".equals(receipt(commandId).getTaskType()))
                attempt(s,0,"complete-"+commandId,success?"SUCCEEDED":"FAILED");
        }
        state(s,success?"AVAILABLE":aborted?"ABORTED":"CLEANUP",success || aborted ? "SUCCEEDED":"RETRY",0);
    }
    FileView saved(FileOperationTask t) {
        var result=object(t.getResult());
        if ("UPLOAD_NAME_EXISTS".equals(result.path("reason").asText())) throw StorageFailure.uploadNameExists();
        if (t.getStatus()==TaskStatus.ALERT) throw StorageFailure.uploadFailed();
        return json.convertValue(result.get("file"),FileView.class);
    }
}
