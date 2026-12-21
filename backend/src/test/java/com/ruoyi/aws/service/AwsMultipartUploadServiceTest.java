package com.ruoyi.aws.service;

import org.junit.jupiter.api.Test;
import java.util.*;
import java.time.Instant;
import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.storage.*;
import com.ruoyi.aws.domain.FileObject;
import com.ruoyi.aws.storage.S3ObjectGateway.Identity;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@TestPropertySource(properties="aws.upload.recovery-delay-ms=3600000")
class AwsMultipartUploadServiceTest extends MetadataHttpFixture {
    static final String SHA = "ab".repeat(32);

    Map<String,Object> upload(String name) {
        return new HashMap<>(Map.of("projectId",project,"folderId",root,"displayName",name,
                "contentType","application/zip","sizeBytes",64,"sha256",SHA));
    }

    @MockBean S3ObjectGateway s3;
    @MockBean S3BatchChecksum batchChecksum;
    @MockBean UploadVerificationExecutor verificationWorker;
    @Autowired AwsMultipartUploadService service;
    @Autowired MigrationCopyVerifier migrationCopies;
    @org.junit.jupiter.api.BeforeEach void verifiedStorage() {
        when(s3.complete(any(),any(),any(),anyList(),anyLong(),any())).thenAnswer(call->{
            var file=call.getArgument(1,FileObject.class);
            Identity response=s3.complete(call.getArgument(0),file,call.getArgument(2),call.getArgument(3),call.getArgument(4));
            if (response!=null) {
                java.util.function.Consumer<S3ObjectGateway.Publication> capture=call.getArgument(5);
                capture.accept(new S3ObjectGateway.Publication(file.getObjectKey(),response.version(),response.etag()));
            }
            return response;
        });
        when(s3.verifySnapshot(any(),any(),any(),anyString())).thenAnswer(call->call.getArgument(2));
    }
    String nonce;
    static final String TAG="f0".repeat(16);
    final Map<String,Object> finish=Map.of("sha256",SHA,"parts",List.of(Map.of("partNumber",1,"etag",TAG)));

    long open() throws Exception {
        when(s3.open(any(),any(),anyString())).thenAnswer(i->{nonce=i.getArgument(2); return "remote";});
        when(s3.sign(any(),any(),eq("remote"),eq(1),eq(64L)))
                .thenReturn(new S3ObjectGateway.Signed("https://example.test/part",Instant.now().plusSeconds(900)));
        var row=data(send("POST","uploads/initiate",upload("package.zip"),"init").andExpect(status().isCreated()));
        assertThat(data(send("POST","uploads/initiate",upload("package.zip"),"init").andExpect(status().isCreated()))).isEqualTo(row);
        verify(s3,times(1)).open(any(),any(),anyString());
        send("POST","uploads/initiate",upload("different.zip"),"init").andExpect(status().isConflict());
        return row.get("uploadId").asLong();
    }

    long imageTarget() {
        long id=file(root,"photo.png");
        jdbc.update("UPDATE tb_file_object SET content_type='image/png',extension='png' WHERE id=?",id);
        return id;
    }
    long failedImage() {
        long id=imageTarget();
        jdbc.update("UPDATE tb_file_object SET status='FAILED',failure_kind='UPLOAD' WHERE id=?",id);
        return id;
    }
    @Test void failedUploadCanBeRenamedAndDismissedWithoutChangingItsLifecycle() throws Exception {
        long failed=failedImage();
        call("PUT","files/"+failed+"/rename",Map.of("displayName","retry.png"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.displayName").value("retry.png"));
        call("DELETE","files/"+failed+"/failed-record",null).andExpect(status().isNoContent());
        call("DELETE","files/"+failed+"/failed-record",null).andExpect(status().isNoContent());
        call("GET","files?projectId="+project,null).andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE id=?",String.class,failed)).isEqualTo("FAILED");
    }
    @Test void availableAndReconciliationFilesCannotBeDismissedAsUploadFailures() throws Exception {
        long available=imageTarget();
        call("DELETE","files/"+available+"/failed-record",null).andExpect(status().isConflict());
        jdbc.update("UPDATE tb_file_object SET status='FAILED',failure_kind='RECONCILIATION' WHERE id=?",available);
        call("DELETE","files/"+available+"/failed-record",null).andExpect(status().isConflict());
    }
    @Test void successfulRetryDismissesItsFailedSourceOnlyAfterVerification() throws Exception {
        long failed=failedImage();
        when(s3.open(any(),any(),anyString())).thenAnswer(i->{nonce=i.getArgument(2);return "remote";});
        when(s3.sign(any(),any(),anyString(),eq(1),eq(64L))).thenReturn(new S3ObjectGateway.Signed("https://example.test/part",Instant.now().plusSeconds(900)));
        var body=upload("photo.png");body.put("contentType","image/png");body.put("retryFileId",failed);
        long session=data(send("POST","uploads/initiate",body,"retry-failed").andExpect(status().isCreated())).get("uploadId").asLong();
        assertThat(jdbc.queryForObject("SELECT failed_dismissed_at IS NULL FROM tb_file_object WHERE id=?",Boolean.class,failed)).isTrue();
        call("POST","uploads/"+session+"/parts/sign",Map.of("partNumber",1)).andExpect(status().isOk());
        var head=new Identity("v1",TAG,64,"image/png",Map.of("sha256",SHA,"upload-session",nonce),SHA);
        when(s3.complete(any(),any(),any(),anyList(),anyLong())).thenReturn(head);
        when(s3.head(any(),any(),isNull())).thenReturn(head);
        send("POST","uploads/"+session+"/complete",finish,"confirm-retry").andExpect(status().isOk());
        call("GET","files?projectId="+project,null).andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1));
        assertThat(jdbc.queryForObject("SELECT failed_dismissed_at IS NOT NULL FROM tb_file_object WHERE id=?",Boolean.class,failed)).isTrue();
    }
    @Test void unsuccessfulRetryKeepsItsSourceVisible() throws Exception {
        long failed=failedImage();
        when(s3.open(any(),any(),anyString())).thenReturn("remote");
        var body=upload("photo.png");body.put("contentType","image/png");body.put("retryFileId",failed);
        long session=data(send("POST","uploads/initiate",body,"retry-failed").andExpect(status().isCreated())).get("uploadId").asLong();
        send("POST","uploads/"+session+"/abort",Map.of(),"abort-retry").andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT failed_dismissed_at IS NULL FROM tb_file_object WHERE id=?",Boolean.class,failed)).isTrue();
    }
    long openImageUpdate(long target) throws Exception {
        when(s3.open(any(),any(),anyString())).thenAnswer(i->{nonce=i.getArgument(2);return "remote";});
        when(s3.sign(any(),any(),anyString(),eq(1),eq(64L))).thenReturn(new S3ObjectGateway.Signed("https://example.test/part",Instant.now().plusSeconds(900)));
        var body=upload("photo.png");body.put("contentType","image/png");body.put("replaceFileId",target);
        return data(send("POST","uploads/initiate",body,"image-update").andExpect(status().isCreated())).get("uploadId").asLong();
    }
    @Test void imageUpdatePreservesOriginalUntilVerificationThenRecyclesIt() throws Exception {
        long original=imageTarget(),session=openImageUpdate(original);
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE id=?",String.class,original)).isEqualTo("AVAILABLE");
        call("POST","uploads/"+session+"/parts/sign",Map.of("partNumber",1)).andExpect(status().isOk());
        var head=new Identity("v1",TAG,64,"image/png",Map.of("sha256",SHA,"upload-session",nonce),null);
        when(s3.complete(any(),any(),any(),anyList(),anyLong())).thenReturn(head);
        when(s3.head(any(),any(),eq("v1"))).thenReturn(head);
        when(s3.head(any(),any(),isNull())).thenReturn(head);
        when(s3.streamObjectSha256(any(),any(),eq(head),any())).thenThrow(software.amazon.awssdk.core.exception.SdkClientException.create("network")).thenReturn(SHA);
        send("POST","uploads/"+session+"/complete",finish,"confirm-image").andExpect(status().isAccepted());
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
        jdbc.update("UPDATE tb_file_operation_task SET next_retry_at=CURRENT_TIMESTAMP(6) WHERE id=?",session);
        service.recover(session);
        var completed=data(send("POST","uploads/"+session+"/complete",finish,"confirm-image").andExpect(status().isOk()));
        assertThat(completed.get("displayName").asText()).isEqualTo("photo.png");
        assertThat(completed.get("status").asText()).isEqualTo("AVAILABLE");
        assertThat(completed.get("id").asLong()).isNotEqualTo(original);
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE id=?",String.class,original)).isEqualTo("RECYCLED");
        assertThat(jdbc.queryForObject("SELECT purge_after>recycled_at FROM tb_file_object WHERE id=?",Boolean.class,original)).isTrue();
    }
    @Test void failedImageUpdateLeavesOriginalAvailable() throws Exception {
        long original=imageTarget(),session=openImageUpdate(original);
        call("POST","uploads/"+session+"/parts/sign",Map.of("partNumber",1)).andExpect(status().isOk());
        when(s3.complete(any(),any(),any(),anyList(),anyLong())).thenThrow(new S3ObjectGateway.IntegrityFailure());
        send("POST","uploads/"+session+"/complete",finish,"confirm-image").andExpect(status().isUnprocessableEntity());
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE id=?",String.class,original)).isEqualTo("AVAILABLE");
    }
    void referenceImage(long file) {
        jdbc.update("""
            INSERT INTO tb_version_release(release_no,project_id,merchant_no,platform,channel,release_type,version,status,created_by,updated_by)
            VALUES (?,?,?,'ios','stable','package','1','DRAFT','test','test')
            """,UUID.randomUUID().toString(),project,merchant);
        long release=jdbc.queryForObject("SELECT MAX(id) FROM tb_version_release WHERE project_id=?",Long.class,project);
        jdbc.update("INSERT INTO tb_version_release_file(release_id,file_id,file_role,project_id,sort_order,required_flag,created_by,updated_by) VALUES (?,?,'RESOURCE',?,0,1,'test','test')",release,file,project);
    }
    @Test void referencedImageCannotStartAnUpdate() throws Exception {
        long original=imageTarget();referenceImage(original);
        var body=upload("photo.png");body.put("contentType","image/png");body.put("replaceFileId",original);
        send("POST","uploads/initiate",body,"blocked-image").andExpect(status().isConflict());
        verify(s3,never()).open(any(),any(),any());
    }
    @Test void aReferenceAddedDuringUploadPreservesOriginalAndRejectsReplacement() throws Exception {
        long original=imageTarget(),session=openImageUpdate(original);referenceImage(original);
        call("POST","uploads/"+session+"/parts/sign",Map.of("partNumber",1)).andExpect(status().isOk());
        var head=new Identity("v1",TAG,64,"image/png",Map.of("sha256",SHA,"upload-session",nonce),SHA);
        when(s3.complete(any(),any(),any(),anyList(),anyLong())).thenReturn(head);
        when(s3.head(any(),any(),isNull())).thenReturn(head);
        send("POST","uploads/"+session+"/complete",finish,"confirm-image").andExpect(status().isUnprocessableEntity());
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE id=?",String.class,original)).isEqualTo("AVAILABLE");
    }

    @Test void anOpenUploadCanBeAbortedByFileAfterBrowserStateIsLost() throws Exception {
        long session=open();
        long fileId=jdbc.queryForObject("SELECT business_id FROM tb_file_operation_task WHERE id=?",Long.class,session);
        send("POST","uploads/files/"+fileId+"/abort",Map.of(),"abort-lost-upload").andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE id=?",String.class,fileId)).isEqualTo("FAILED");
        verify(s3).abort(any(),any(),eq("remote"));
        var retry = upload("package.zip");
        send("POST","uploads/initiate",retry,"same-name").andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail.reason").value("UPLOAD_NAME_EXISTS"));
        retry.put("retryFileId",fileId);
        var reopened=data(send("POST","uploads/initiate",retry,"new-upload").andExpect(status().isCreated()));
        String key=jdbc.queryForObject("SELECT object_key FROM tb_file_object WHERE id=?",String.class,reopened.path("fileId").asLong());
        assertThat(key).contains("/objects/by-folder/.file-center-versions/").endsWith("/package.zip");
    }

    @Test void migratedExternalFilesCanAdoptVerifiedStorage() throws Exception {
        long target=newConfig();
        long f=importedExternalFile();
        var release=data(call("POST","releases",Map.of("projectId",project,"platform","ios","channel","stable",
                "version","1","minVersion","1","releaseType","package","files",List.of(Map.of("fileId",f,
                "fileRole","PACKAGE","sortOrder",0,"requiredFlag",true))))).get("id").asLong();
        call("POST","releases/"+release+"/publish",null).andExpect(status().isOk());
        edit(project,Map.of("projectName","App","status","ENABLED","storageConfigId",target)).andExpect(status().isOk());
        verify(verifier).verifyForBinding(eq(target),anyString());
        assertThat(jdbc.queryForObject("SELECT storage_config_id FROM tb_file_object WHERE id=? AND external_url='https://cdn.example/old'",Long.class,f)).isEqualTo(target);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_version_release_file WHERE release_id=? AND file_id=? AND active",Long.class,release,f)).isOne();
        open();
        assertThat(jdbc.queryForObject("SELECT storage_config_id FROM tb_file_object WHERE project_id=? AND origin='S3'",Long.class,project)).isEqualTo(target);
    }

    private long importedExternalFile() {
        String actor="service:legacy-release-import";
        jdbc.update("""
                INSERT INTO tb_legacy_release_project_snapshot(merchant_no,project_code)
                SELECT merchant_no,project_code FROM tb_storage_project WHERE id=?
                """,project);
        jdbc.update("UPDATE tb_storage_project SET created_by=? WHERE id=?",actor,project);
        jdbc.update("UPDATE tb_aws_storage_config SET created_by=?,status='DISABLED',access_key_ciphertext='',secret_key_ciphertext='' WHERE id=?",actor,config);
        jdbc.update("""
                INSERT INTO tb_file_object(project_id,folder_id,storage_config_id,display_name,origin,external_url,
                status,created_by,updated_by) VALUES (?,?,?,'legacy','EXTERNAL','https://cdn.example/old','AVAILABLE',?,?)
                """,project,root,config,actor,actor);
        return jdbc.queryForObject("SELECT id FROM tb_file_object WHERE project_id=?",Long.class,project);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"S3","BILL","MIGRATION","ORDINARY_BINDING"})
    void externalBootstrapRefusesConflictingInventory(String conflict) throws Exception {
        long f=importedExternalFile(),target=newConfig();
        switch(conflict) {
            case "S3" -> file(root,"retained.bin");
            case "BILL" -> jdbc.update("""
                    INSERT INTO tb_project_bill(project_id,period_type,period_start,period_end,currency,status,total_amount,created_by,updated_by)
                    VALUES (?,'DAY','2026-01-01','2026-01-02','USD','OPEN',0,'fixture','fixture')
                    """,project);
            case "MIGRATION" -> jdbc.update("""
                    INSERT INTO tb_file_operation_task(merchant_no,project_id,task_type,operation,subject_id,key_hash,payload_hash,payload,status,created_by,updated_by)
                    VALUES (?,?,'STORAGE_MIGRATE','migrate','service:test',REPEAT('a',64),REPEAT('b',64),JSON_OBJECT('sourceConfigId',?,'targetConfigId',?),'PENDING','fixture','fixture')
                    """,merchant,project,config,target);
            case "ORDINARY_BINDING" -> jdbc.update("UPDATE tb_aws_storage_config SET created_by='fixture' WHERE id=?",config);
        }
        edit(project,Map.of("projectName","App","status","ENABLED","storageConfigId",target)).andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT storage_config_id FROM tb_file_object WHERE id=?",Long.class,f)).isEqualTo(config);
        assertThat(jdbc.queryForObject("SELECT storage_config_id FROM tb_storage_project WHERE id=?",Long.class,project)).isEqualTo(config);
    }
    Identity identity(String full) { return new Identity("v1",TAG,64,"application/zip",Map.of("sha256",SHA,"upload-session",nonce),full); }

    @Test void failedIntegrityReplayKeepsTheFailureAndReleasesName() throws Exception {
        long session=open();
        call("POST","uploads/"+session+"/parts/sign",Map.of("partNumber",2)).andExpect(status().isBadRequest());
        var url=data(call("POST","uploads/"+session+"/parts/sign",Map.of("partNumber",1)).andExpect(status().isOk()));
        String sign="uploads/"+session+"/parts/sign",complete="uploads/"+session+"/complete";
        call("POST",sign,Map.of("partNumber",true)).andExpect(status().isBadRequest());
        var report=Map.of("partNumber",1,"attemptId",url.get("attemptId").asText(),"outcome","SUCCEEDED");
        call("POST",sign,Map.of("partNumber",1,"results",List.of(report,report))).andExpect(status().isOk());
        call("POST",sign,Map.of("partNumber",1,"results",List.of(Map.of("partNumber",1,"attemptId",url.get("attemptId").asText(),"outcome","FAILED"))))
                .andExpect(status().isConflict());
        call("POST",complete,Map.of("sha256","0".repeat(64),"parts",finish.get("parts"))).andExpect(status().isBadRequest());
        when(s3.complete(any(),any(),any(),anyList(),anyLong())).thenReturn(identity("1".repeat(64)));
        send("POST",complete,finish,"finish").andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("UPLOAD_FAILED"));
        send("POST",complete,finish,"finish").andExpect(status().isUnprocessableEntity());
        verify(s3).complete(any(),any(),any(),anyList(),anyLong());
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE project_id=?",String.class,project)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_operation_task WHERE project_id=? AND task_type='UPLOAD_EVENT' AND result IS NOT NULL",Integer.class,project)).isEqualTo(2);
    }

    @Test void pendingReplyRequiresOnlyUploadPermissionAndWorkerFinalizesScopedJobExactlyOnce() throws Exception {
        long session=open();
        String path="uploads/"+session;
        send("POST",path+"/complete",finish,"finish").andExpect(status().isBadRequest());
        call("POST",path+"/parts/sign",Map.of("partNumber",1)).andExpect(status().isOk());
        String objectKey=jdbc.queryForObject("SELECT object_key FROM tb_file_object WHERE project_id=?",String.class,project);
        assertThat(objectKey).isEqualTo("merchant/"+merchant+"/project/app/objects/by-folder/package.zip");
        Identity head=identity(null);
        when(s3.complete(any(),any(),any(),anyList(),anyLong())).thenReturn(head);
        when(s3.head(any(),any(),eq("v1"))).thenReturn(head);
        when(s3.head(any(),any(),isNull())).thenReturn(head);
        when(s3.streamObjectSha256(any(),any(),eq(head),any())).thenThrow(software.amazon.awssdk.core.exception.SdkClientException.create("network")).thenReturn(SHA);
        jdbc.update("UPDATE sys_role_permission rp JOIN sys_user_role ur ON ur.role_id=rp.role_id SET rp.permission='aws:file:upload' WHERE ur.user_id=?",user);
        send("POST",path+"/complete",finish,"finish").andExpect(status().isAccepted()).andExpect(header().string("Retry-After","15"));
        send("POST",path+"/complete",finish,"finish").andExpect(status().isAccepted());
        verifyNoInteractions(batchChecksum);
        var actor=new LoginUser(user,"test",Set.of());
        jdbc.update("UPDATE tb_file_operation_task SET next_retry_at=CURRENT_TIMESTAMP(6) WHERE id=?",session);
        service.advance(session,actor);
        var ready=data(send("POST",path+"/complete",finish,"finish").andExpect(status().isOk()));
        assertThat(ready.path("status").asText()).isEqualTo("AVAILABLE");
        verifyNoInteractions(batchChecksum);
        verify(s3).complete(any(),any(),any(),anyList(),anyLong());
        jdbc.update("UPDATE tb_file_object SET display_name='renamed.zip' WHERE project_id=?",project);
        assertThat(data(send("POST",path+"/complete",finish,"finish").andExpect(status().isOk()))).isEqualTo(ready);
        jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=?",user);
        send("POST",path+"/complete",finish,"finish").andExpect(status().isNotFound());
    }

    @Test void conflictingDuplicateObservationsCannotOverwriteTheFirstReportedResult() throws Exception {
        long id=open();
        String path="uploads/"+id+"/parts/sign";
        var first=data(call("POST",path,Map.of("partNumber",1)).andExpect(status().isOk()));
        var ok=Map.of("partNumber",1,"attemptId",first.get("attemptId").asText(),"outcome","SUCCEEDED");
        var bad=Map.of("partNumber",1,"attemptId",first.get("attemptId").asText(),"outcome","FAILED");
        call("POST",path,Map.of("partNumber",1,"results",List.of(ok,bad))).andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_operation_task WHERE project_id=? AND task_type='UPLOAD_EVENT' AND result IS NOT NULL",
                Integer.class,project)).isZero();
    }

    @Autowired UploadRecovery recovery;

    private void runQueuedRecoveryNow() {
        when(verificationWorker.submit(anyLong(),any(Runnable.class))).thenAnswer(call->{
            call.getArgument(1,Runnable.class).run();return true;
        });
        recovery.recover();
    }

    @Test void revokingAnOwnerDoesNotStrandAnExpiredUpload() throws Exception {
        long id=open();
        jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=?",user);
        jdbc.update("UPDATE tb_file_operation_task SET next_retry_at=CURRENT_TIMESTAMP(6) WHERE id=?",id);
        call("POST","uploads/"+id+"/parts/sign",Map.of("partNumber",1)).andExpect(status().isNotFound());
        runQueuedRecoveryNow();
        verify(s3).abort(any(),any(),eq("remote"));
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE project_id=?",String.class,project)).isEqualTo("FAILED");
    }

    @Test void anActiveMigrationFreezesSigningCompletionAndAbort() throws Exception {
        long id=open();
        jdbc.update("""
                INSERT INTO tb_file_operation_task(merchant_no,project_id,task_type,operation,subject_id,key_hash,payload_hash,
                    payload,status,lease_until,created_by,updated_by)
                VALUES (?,?,'STORAGE_MIGRATE','migration','service:test',REPEAT('a',64),REPEAT('b',64),
                    JSON_OBJECT(),'RUNNING',CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR,'test','test')
                """,merchant,project);
        String path="uploads/"+id;
        call("POST",path+"/parts/sign",Map.of("partNumber",1)).andExpect(status().isConflict());
        send("POST",path+"/complete",finish,"finish").andExpect(status().isConflict());
        send("POST",path+"/abort",null,"abort").andExpect(status().isConflict());
        verify(s3,never()).abort(any(),any(),any());
    }

    @Test void unobservedSessionExpiryAndLostCreateResponseAreRecovered() throws Exception {
        when(s3.open(any(),any(),anyString())).thenThrow(software.amazon.awssdk.core.exception.SdkClientException.create("timeout"))
                .thenReturn("remote");
        send("POST","uploads/initiate",upload("reconcile.zip"),"init").andExpect(status().isServiceUnavailable());
        long id=jdbc.queryForObject("SELECT id FROM tb_file_operation_task WHERE project_id=? AND task_type='UPLOAD_INIT'",Long.class,project);
        var actor=new LoginUser(user,"worker",Set.of());
        jdbc.update("UPDATE tb_file_operation_task SET next_retry_at=CURRENT_TIMESTAMP(6) WHERE id=?",id);
        service.advance(id,actor);
        send("POST","uploads/initiate",upload("reconcile.zip"),"init").andExpect(status().isCreated());
        jdbc.update("UPDATE tb_file_operation_task SET next_retry_at=UTC_TIMESTAMP(6) WHERE id=?",id);
        service.advance(id,actor);
        verify(s3).abort(any(),any(),eq("remote"));
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE project_id=?",String.class,project)).isEqualTo("FAILED");
    }

    @Test void sessionSurvivesAnotherProjectBindingButBlocksChangedDestinationOrMigration() throws Exception {
        long session=open();
        // Adding a member to a shared configuration increments config_version but leaves route_version unchanged.
        createProject(newScopedMerchant(),"also").andExpect(status().isCreated());
        String sign="uploads/"+session+"/parts/sign";
        call("POST",sign,Map.of("partNumber",1)).andExpect(status().isOk());
        jdbc.update("UPDATE tb_aws_storage_config SET config_version=config_version+1 WHERE id=?",config);
        call("POST",sign,Map.of("partNumber",1)).andExpect(status().isConflict());
        jdbc.update("UPDATE tb_file_operation_task SET next_retry_at=CURRENT_TIMESTAMP(6) WHERE id=?",session);
        runQueuedRecoveryNow();
        verify(s3).abort(any(),any(),eq("remote"));
    }

    @Test void terminalReceiptSurvivesRotationAndRebindingAndAcceptsOpaquePartTags() throws Exception {
        long id=open();
        call("POST","uploads/"+id+"/parts/sign",Map.of("partNumber",1)).andExpect(status().isOk());
        Identity head=identity(SHA);
        when(s3.complete(any(),any(),any(),anyList(),anyLong())).thenReturn(head);
        when(s3.head(any(),any(),isNull())).thenReturn(head);
        var opaque=Map.of("sha256",SHA,"parts",List.of(Map.of("partNumber",1,"etag","\"opaque-Tag+/v2:09\"")));
        String path="uploads/"+id+"/complete";
        var saved=data(send("POST",path,opaque,"done").andExpect(status().isOk()));
        assertThat(saved.path("objectVersionId").asText()).isEqualTo("v1");
        assertThat(jdbc.queryForObject("SELECT object_version_id FROM tb_file_object WHERE project_id=?",String.class,project)).isEqualTo("v1");
        jdbc.update("UPDATE tb_storage_project SET binding_version=binding_version+1,storage_config_id=? WHERE id=?",newConfig(),project);
        assertThat(data(send("POST",path,opaque,"done").andExpect(status().isOk()))).isEqualTo(saved);
        send("POST",path,finish,"done").andExpect(status().isConflict());
        jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=?",user);
        send("POST",path,opaque,"done").andExpect(status().isNotFound());
    }

    @Test void smallUploadBecomesAvailableWithoutCreatingBatchJob() throws Exception {
        long id=open();call("POST","uploads/"+id+"/parts/sign",Map.of("partNumber",1)).andExpect(status().isOk());
        Identity head=identity(null);
        when(s3.complete(any(),any(),any(),anyList(),anyLong())).thenReturn(head);
        when(s3.streamObjectSha256(any(),any(),eq(head),any())).thenReturn(SHA);
        when(s3.head(any(),any(),isNull())).thenReturn(head);
        send("POST","uploads/"+id+"/complete",finish,"finish").andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("AVAILABLE"));
        verify(s3).streamObjectSha256(any(),any(),eq(head),any());verifyNoInteractions(batchChecksum);
        assertThat(jdbc.queryForObject("SELECT result->>'$.verificationMethod' FROM tb_file_operation_task WHERE id=?",String.class,id)).isEqualTo("STREAM_SHA256");
    }
    @Test void smallUploadDigestMismatchCannotBecomeAvailable() throws Exception {
        long id=open();call("POST","uploads/"+id+"/parts/sign",Map.of("partNumber",1)).andExpect(status().isOk());
        Identity head=identity(null);when(s3.complete(any(),any(),any(),anyList(),anyLong())).thenReturn(head);
        when(s3.streamObjectSha256(any(),any(),eq(head),any())).thenReturn("cd".repeat(32));
        send("POST","uploads/"+id+"/complete",finish,"finish").andExpect(status().isUnprocessableEntity());
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE project_id=?",String.class,project)).isEqualTo("FAILED");verifyNoInteractions(batchChecksum);
    }
    @Test void smallVerificationCannotPublishAfterCredentialsRotate() throws Exception {
        long id=open();call("POST","uploads/"+id+"/parts/sign",Map.of("partNumber",1)).andExpect(status().isOk());
        Identity head=identity(null);when(s3.complete(any(),any(),any(),anyList(),anyLong())).thenReturn(head);
        when(s3.streamObjectSha256(any(),any(),eq(head),any())).thenAnswer(call->{jdbc.update("UPDATE tb_aws_storage_config SET config_version=config_version+1 WHERE id=?",config);return SHA;});
        when(s3.head(any(),any(),isNull())).thenReturn(head);
        send("POST","uploads/"+id+"/complete",finish,"finish").andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE project_id=?",String.class,project)).isEqualTo("UPLOADING");
        jdbc.update("UPDATE tb_file_operation_task SET lease_until=CURRENT_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?",id);
        service.recover(id);
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE project_id=?",String.class,project)).isEqualTo("FAILED");verifyNoInteractions(batchChecksum);
    }
    private long pendingStream() throws Exception {
        long size=9L*1024*1024;
        when(s3.open(any(),any(),anyString())).thenAnswer(i->{nonce=i.getArgument(2);return "remote";});
        when(s3.sign(any(),any(),eq("remote"),eq(1),eq(size))).thenReturn(new S3ObjectGateway.Signed("https://example.test/part",Instant.now().plusSeconds(900)));
        var input=upload("large.zip");input.put("sizeBytes",size);
        long id=data(send("POST","uploads/initiate",input,"large-init").andExpect(status().isCreated())).get("uploadId").asLong();
        String path="uploads/"+id;
        call("POST",path+"/parts/sign",Map.of("partNumber",1)).andExpect(status().isOk());
        Identity head=new Identity("v1",TAG,size,"application/zip",Map.of("sha256",SHA,"upload-session",nonce),null);
        when(s3.complete(any(),any(),any(),anyList(),anyLong())).thenReturn(head);
        when(s3.head(any(),any(),eq("v1"))).thenReturn(head);
        when(s3.head(any(),any(),isNull())).thenReturn(head);
        send("POST",path+"/complete",finish,"finish").andExpect(status().isAccepted());
        verify(verificationWorker).submit(eq(id),any(Runnable.class));
        verify(s3,never()).streamObjectSha256(any(),any(),any(),any());
        verifyNoInteractions(batchChecksum);
        return id;
    }

    @Test void largeUploadStreamsInBackgroundAndReportsByteProgressWithoutBatch() throws Exception {
        long session=pendingStream();long total=9L*1024*1024;
        long fileId=jdbc.queryForObject("SELECT business_id FROM tb_file_operation_task WHERE id=?",Long.class,session);
        call("GET","files/"+fileId,null).andExpect(jsonPath("$.data.uploadProgress.phase").value("VERIFYING"))
                .andExpect(jsonPath("$.data.uploadProgress.method").value("STREAM_SHA256"));
        when(s3.streamObjectSha256(any(),any(),any(),any())).thenAnswer(call->{
            java.util.function.LongConsumer progress=call.getArgument(3);progress.accept(0);progress.accept(total);return SHA;
        });
        service.recover(session);
        send("POST","uploads/"+session+"/complete",finish,"finish").andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("AVAILABLE"));
        call("GET","files/"+fileId,null).andExpect(jsonPath("$.data.uploadProgress.verifiedBytes").value(total))
                .andExpect(jsonPath("$.data.uploadProgress.totalBytes").value(total));
        verifyNoInteractions(batchChecksum);
    }
    @Test void unfinishedLegacyBatchUploadConvertsToStreamWithoutPollingBatch() throws Exception {
        long session=pendingStream();
        jdbc.update("UPDATE tb_file_operation_task SET result=JSON_SET(result,'$.jobId','legacy-job','$.verificationMethod','S3_BATCH') WHERE id=?",session);
        when(s3.streamObjectSha256(any(),any(),any(),any())).thenReturn(SHA);
        service.recover(session);
        assertThat(jdbc.queryForObject("SELECT result->>'$.legacyJobId' FROM tb_file_operation_task WHERE id=?",String.class,session)).isEqualTo("legacy-job");
        assertThat(jdbc.queryForObject("SELECT result->>'$.jobId' FROM tb_file_operation_task WHERE id=?",String.class,session)).isNull();
        assertThat(jdbc.queryForObject("SELECT result->>'$.verificationMethod' FROM tb_file_operation_task WHERE id=?",String.class,session)).isEqualTo("STREAM_SHA256");
        verifyNoInteractions(batchChecksum);
    }
    @Test void streamHeartbeatCannotPublishAfterLeaseIsLost() throws Exception {
        long session=pendingStream();
        when(s3.streamObjectSha256(any(),any(),any(),any())).thenAnswer(call->{
            jdbc.update("UPDATE tb_file_operation_task SET lease_until=CURRENT_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?",session);
            java.util.function.LongConsumer progress=call.getArgument(3);progress.accept(9L*1024*1024);return SHA;
        });
        assertThatThrownBy(()->service.recover(session)).isInstanceOf(StorageFailure.class);
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE project_id=?",String.class,project)).isEqualTo("UPLOADING");
        verifyNoInteractions(batchChecksum);
    }
    @Test void rotationDuringPollCannotPublishAndFailedReplaySurvivesRotation() throws Exception {
        long id=pendingStream();
        when(s3.streamObjectSha256(any(),any(),any(),any())).thenAnswer(i->{
            jdbc.update("UPDATE tb_aws_storage_config SET config_version=config_version+1 WHERE id=?",config);
            return SHA;
        });
        assertThatThrownBy(()->service.recover(id)).isInstanceOf(StorageFailure.class);
        jdbc.update("UPDATE tb_file_operation_task SET lease_until=CURRENT_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?",id);
        service.recover(id);
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE project_id=?",String.class,project)).isEqualTo("FAILED");
        send("POST","uploads/"+id+"/complete",finish,"finish").andExpect(status().isUnprocessableEntity());
    }

    @Test void latestObjectReplacementDuringPollRejectsPublication() throws Exception {
        long id=pendingStream();
        when(s3.streamObjectSha256(any(),any(),any(),any())).thenReturn(SHA);
        when(s3.head(any(),any(),isNull())).thenReturn(new Identity("v2","new",64,"application/zip",Map.of(),SHA));
        service.recover(id);
        send("POST","uploads/"+id+"/complete",finish,"finish").andExpect(status().isUnprocessableEntity());
        assertThat(jdbc.queryForObject("SELECT result->>'$.version' FROM tb_file_operation_task WHERE id=?",String.class,id)).isEqualTo("v1");
        service.recover(id);
        verify(s3).cleanup(any(),any(),eq(nonce),eq("remote"),eq("v1"));
    }

    @Test void aPermanentSdkFailureTerminatesAndTransientFailuresBackOffToAnAlert() throws Exception {
        long id=pendingStream();
        when(s3.streamObjectSha256(any(),any(),any(),any())).thenThrow(software.amazon.awssdk.core.exception.SdkClientException.create("network"));
        for (int i=0;i<10;i++) {
            jdbc.update("UPDATE tb_file_operation_task SET next_retry_at=CURRENT_TIMESTAMP(6) WHERE id=?",id);
            service.recover(id);
            if (i==1) assertThat(jdbc.queryForObject("SELECT TIMESTAMPDIFF(SECOND,CURRENT_TIMESTAMP,next_retry_at) FROM tb_file_operation_task WHERE id=?",Long.class,id)).isGreaterThan(30);
        }
        send("POST","uploads/"+id+"/complete",finish,"finish").andExpect(status().isUnprocessableEntity());
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_operation_task WHERE project_id=? AND task_type='UPLOAD_CONFIRM'",String.class,project)).isEqualTo("ALERT");
    }

    @Test void aRequestTimeoutFromAwsIsRetryableEvenWhenHttpStatusIs400() throws Exception {
        long id=pendingStream();
        var detail=software.amazon.awssdk.awscore.exception.AwsErrorDetails.builder().errorCode("RequestTimeout").build();
        when(s3.streamObjectSha256(any(),any(),any(),any())).thenThrow(software.amazon.awssdk.services.s3.model.S3Exception.builder()
                .statusCode(400).awsErrorDetails(detail).build());
        for (int i=0;i<10;i++) {
            jdbc.update("UPDATE tb_file_operation_task SET next_retry_at=CURRENT_TIMESTAMP(6) WHERE id=?",id);
            service.recover(id);
            send("POST","uploads/"+id+"/complete",finish,"finish").andExpect(status().is(i==9?422:202));
        }
    }

    @Test void nonretryableDependencyDenialTerminatesTheFirstConfirmation() throws Exception {
        long id=pendingStream();
        when(s3.streamObjectSha256(any(),any(),any(),any())).thenThrow(software.amazon.awssdk.services.s3.model.S3Exception.builder().statusCode(403).build());
        service.recover(id);
        send("POST","uploads/"+id+"/complete",finish,"finish").andExpect(status().isUnprocessableEntity());
    }

    @Test void unsupportedChecksumProviderReleasesReservationAndPreservesFailedReceipt() throws Exception {
        long id=open();
        String path="uploads/"+id;
        call("POST",path+"/parts/sign",Map.of("partNumber",1)).andExpect(status().isOk());
        Identity h=identity(null);
        when(s3.complete(any(),any(),any(),anyList(),anyLong())).thenReturn(h);
        when(s3.head(any(),any(),eq("v1"))).thenReturn(h);
        when(s3.streamObjectSha256(any(),any(),any(),any())).thenThrow(new S3ObjectGateway.UnsupportedChecksum());
        send("POST",path+"/complete",finish,"finish").andExpect(status().isUnprocessableEntity());
        service.recover(id);
        send("POST",path+"/complete",finish,"finish").andExpect(status().isUnprocessableEntity());
        assertThat(jdbc.queryForObject("SELECT active_name IS NULL FROM tb_file_object WHERE project_id=?",Boolean.class,project)).isTrue();
    }

    private long migration(long dest) {
        jdbc.update("""
                INSERT INTO tb_file_operation_task(merchant_no,project_id,task_type,operation,subject_id,business_id,key_hash,payload_hash,payload,target_route_version,status,created_by,updated_by)
                SELECT ?,?,'STORAGE_MIGRATE','migration','service:test',?,REPEAT('a',64),REPEAT('b',64),
                    JSON_OBJECT('sourceStorageConfigId',?,'targetStorageConfigId',?,'bindingVersion',0,'targetConfigVersion',0,
                    'targetIdentityHash',SHA2(CAST(JSON_ARRAY(provider,verified_account_id,region,bucket,endpoint,path_style_access,kms_key_id) AS CHAR CHARACTER SET utf8mb4),256)),
                    route_version,'PENDING','test','test' FROM tb_aws_storage_config WHERE id=?
                """,merchant,project,project,config,dest,dest);
        return jdbc.queryForObject("SELECT id FROM tb_file_operation_task WHERE project_id=? AND task_type='STORAGE_MIGRATE'",Long.class,project);
    }

    @Test void copiedNonceCannotBePublishedOrCleanedAutomatically() throws Exception {
        long id=open();
        String path="uploads/"+id;
        call("POST",path+"/parts/sign",Map.of("partNumber",1)).andExpect(status().isOk());
        when(s3.complete(any(),any(),any(),anyList(),anyLong())).thenThrow(new S3ObjectGateway.UnprovenVersion());
        send("POST",path+"/complete",finish,"finish").andExpect(status().isUnprocessableEntity());
        assertThat(tasks.selectById(id).getStatus().name()).isEqualTo("ALERT");
        assertThat(json.readTree(tasks.selectById(id).getResult()).path("stage").asText()).isEqualTo("MANUAL_REVIEW");
        String sessionNonce=nonce;
        recovery.recover();
        verify(s3,never()).cleanup(any(),any(),eq(sessionNonce),any(),any());
        long migration=migration(newConfig());
        assertThat(tasks.claim(migration,0,Instant.now(),Instant.now().plusSeconds(120),"service:test")).isOne();
        assertThat(tasks.verifyStorageMigration(migration,1,"service:test")).isOne();
    }

    @Test void switchedLegacyMigrationCompletesItsReceiptWithAnOpenUpload() throws Exception {
        long id=open(),dest=newConfig(),migration=migration(dest);
        jdbc.update("UPDATE tb_storage_project SET storage_config_id=?,binding_version=1 WHERE id=?",dest,project);
        jdbc.update("UPDATE tb_file_object SET storage_config_id=? WHERE project_id=?",dest,project);
        jdbc.update("""
                UPDATE tb_file_operation_task SET status='RUNNING',lease_until=CURRENT_TIMESTAMP(6)-INTERVAL 1 SECOND,
                    claim_version=1,updated_by='old-worker',result=JSON_OBJECT('verified',true,'switched',true)
                WHERE id=?
                """,migration);
        recovery.recover();
        assertThat(tasks.selectById(migration).getStatus().name()).isEqualTo("SUCCEEDED");
        assertThat(json.readTree(tasks.selectById(migration).getResult()).path("switched").asBoolean()).isTrue();
        assertThat(json.readTree(tasks.selectById(id).getPayload()).path("storageConfigId").asLong()).isEqualTo(config);
    }

    @Test void migrationSwitchesOnlyToVerifiedDestinationVersions() {
        long file=file(root,"source.zip"),dest=newConfig(),migration=migration(dest);
        jdbc.update("UPDATE tb_file_object SET object_version_id='source-version',etag='source-etag' WHERE id=?",file);
        assertThat(tasks.claim(migration,0,Instant.now(),Instant.now().plusSeconds(120),"service:test")).isOne();
        assertThat(tasks.verifyStorageMigration(migration,1,"service:test")).isZero();
        assertThat(tasks.recordMigrationFileVersion(migration,1,"service:test",file,"wrong-version","destination-version","new-tag",true)).isZero();
        assertThat(tasks.recordMigrationFileVersion(migration,1,"service:test",file,"source-version","destination-version","new-tag",true)).isOne();
        assertThat(tasks.verifyStorageMigration(migration,1,"service:test")).isOne();
        assertThat(storageProjects.completeMigration(project,config,dest,0,migration,1,"service:test")).isPositive();
        assertThat(jdbc.queryForMap("SELECT storage_config_id,object_version_id,etag FROM tb_file_object WHERE id=?",file))
                .containsEntry("storage_config_id",dest).containsEntry("object_version_id","destination-version").containsEntry("etag","new-tag");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void unversionedSourceNeedsADestinationReceipt(boolean lostVersion) {
        long file=file(root,"ordinary.bin"),destination=newConfig(),task=migration(destination);
        assertThat(tasks.claim(task,0,Instant.now(),Instant.now().plusSeconds(120),"worker")).isOne();
        assertThat(tasks.verifyStorageMigration(task,1,"worker")).isZero();
        assertThat(tasks.recordMigrationFileVersion(task,1,"worker",file,null,null,"copied-tag",true)).isZero();
        assertThat(tasks.recordMigrationFileVersion(task,1,"worker",file,null,"null","copied-tag",true)).isZero();
        when(s3.inspectMigrationCopy(argThat(target->target.getId()==destination),argThat(source->source.getId()==file),anyString(),
                eq("copied-version"),eq("copied-tag"))).thenReturn(new S3ObjectGateway.CopyEvidence(true,"copied-version","copied-tag"))
                .thenThrow(new S3ObjectGateway.IntegrityFailure());
        migrationCopies.record(task,1,"worker",file,"copied-version","copied-tag");
        assertThat(tasks.verifyStorageMigration(task,1,"worker")).isOne();
        if (lostVersion) {
            org.assertj.core.api.Assertions.assertThatThrownBy(()->migrationCopies.record(task,1,"worker",file,"copied-version","copied-tag"))
                    .isInstanceOf(S3ObjectGateway.IntegrityFailure.class);
            assertThat(jdbc.queryForObject("SELECT status FROM tb_file_publication_location WHERE owner_task_id=? AND purpose='MIGRATION'",
                    String.class,task)).isEqualTo("REVIEW");
            assertThat(tasks.verifyStorageMigration(task,1,"worker")).isZero();
            assertThat(storageProjects.completeMigration(project,config,destination,0,task,1,"worker")).isZero();
            return;
        }
        assertThat(storageProjects.completeMigration(project,config,destination,0,task,1,"worker")).isPositive();
        assertThat(jdbc.queryForMap("SELECT object_version_id,etag FROM tb_file_object WHERE id=?",file))
                .containsEntry("object_version_id","copied-version").containsEntry("etag","copied-tag");
    }

    @Autowired PublicationLocations locations;

    @Test void pendingPublicationDefersTheSameMigrationWithoutRetiringIt() {
        long file=file(root,"legacy.zip"),task=migration(newConfig());
        jdbc.update("""
                INSERT INTO tb_file_publication_location(file_id,storage_config_id,operation_hash,physical_key,physical_etag,read_key,purpose)
                VALUES(?,?,REPEAT('d',64),'legacy','original','published','LEGACY')
                """,file,config);
        assertThat(tasks.claim(task,0,Instant.now(),Instant.now().plusSeconds(120),"worker")).isZero();
        assertThat(tasks.retireObsoleteMigration(task,0,"test","service:retire")).isZero();
        jdbc.update("UPDATE tb_file_publication_location SET status='READY',read_etag='received' WHERE file_id=?",file);
        assertThat(tasks.claim(task,0,Instant.now(),Instant.now().plusSeconds(120),"worker")).isOne();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"REVIEW","CLEANED"})
    void reclaimedUploadChecksTheLeaseBeforeEverySnapshotStep(String retiredState) throws Exception {
        long id=open();
        call("POST","uploads/"+id+"/parts/sign",Map.of("partNumber",1)).andExpect(status().isOk());
        var h=new Identity(null,TAG,64,"application/zip",Map.of("sha256",SHA,"upload-session",nonce),SHA);
        when(s3.complete(any(),any(),any(),anyList(),anyLong())).thenReturn(h);
        when(s3.head(any(),any(),isNull())).thenReturn(h);
        var first=new java.util.concurrent.CountDownLatch(1);
        var resume=new java.util.concurrent.CountDownLatch(1);
        var n=new java.util.concurrent.atomic.AtomicInteger();
        var keys=new java.util.concurrent.CopyOnWriteArrayList<String>();
        var late=new java.util.concurrent.atomic.AtomicBoolean();
        doAnswer(call->{
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
                    .as("retired location cleanup releases database locks").isFalse();
            if (late.get()) throw new S3ObjectGateway.UnprovenVersion(); return null;
        })
                .when(s3).removePlanned(any(),any(),anyString(),any(),any(),anyString());
        doAnswer(call->{
            String key=call.getArgument(5);
            Runnable renew=call.getArgument(6);
            renew.run(); keys.add(key);
            if(n.incrementAndGet()==1) {
                first.countDown();
                assertThat(resume.await(20,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                late.set(true); // An S3 request can finish after the final lease check.
            }
            return new S3ObjectGateway.Publication(key,null,TAG);
        }).when(s3).publishSnapshot(any(),any(),anyString(),isNull(),anyString(),anyString(),any(Runnable.class));
        try(var workers=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var old=workers.submit(()->send("POST","uploads/"+id+"/complete",finish,"finish").andExpect(status().isConflict()));
            assertThat(first.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            jdbc.update("UPDATE tb_file_operation_task SET lease_until=CURRENT_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?",id);
            service.recover(id);
            locations.collectSuperseded(s3);
            assertThat(jdbc.queryForObject("SELECT status FROM tb_file_publication_location WHERE read_key=?",String.class,keys.getFirst())).isEqualTo("RETIRED");
            jdbc.update("UPDATE tb_file_publication_location SET status=?,next_retry_at=NULL WHERE read_key=?",retiredState,keys.getFirst());
            resume.countDown(); old.get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(jdbc.queryForObject("SELECT status='RETIRED' AND next_retry_at<=CURRENT_TIMESTAMP(6) FROM tb_file_publication_location WHERE read_key=?",
                    Boolean.class,keys.getFirst())).as("late receipt re-arms superseded generation").isTrue();
            locations.collectSuperseded(s3);
            assertThat(jdbc.queryForObject("SELECT status FROM tb_file_publication_location WHERE read_key=?",String.class,keys.getFirst())).isEqualTo("REVIEW");
            assertThat(keys).hasSize(2).doesNotHaveDuplicates();
            assertThat(jdbc.queryForObject("SELECT published_object_key FROM tb_file_object WHERE project_id=?",String.class,project))
                    .isEqualTo(keys.getLast());
            send("POST","uploads/"+id+"/complete",finish,"finish").andExpect(status().isOk());
        } finally {resume.countDown();}
    }

    @Test void plainMigrationTargetMustSealItsReadAddressBeforeCutover() {
        long file=file(root,"source.bin"),dest=newConfig(),migration=migration(dest);
        jdbc.update("UPDATE tb_file_object SET object_version_id='v-src',etag='source-tag' WHERE id=?",file);
        assertThat(tasks.claim(migration,0,Instant.now(),Instant.now().plusSeconds(120),"worker")).isOne();
        assertThat(tasks.recordMigrationFileVersion(migration,1,"worker",file,"v-src",null,"copied-tag",false))
                .as("an ordinary copied key cannot be the published browser address").isZero();
        assertThat(tasks.recordMigrationLocation(migration,1,"worker",file,"v-src",null,"invented-etag",false,
                "source","invented-read-key","copied-tag",null)).as("a typed locator alone cannot stand in for a sealed target").isZero();
    }

    @Test void removedVersionBelongsToAuditAndDoesNotRequireCopy() {
        long file=file(root,"removed.bin"),dest=newConfig(),task=migration(dest);
        jdbc.update("UPDATE tb_file_object SET status='DELETED',object_version_id='old-version',etag='old-tag' WHERE id=?",file);
        assertThat(tasks.claim(task,0,Instant.now(),Instant.now().plusSeconds(120),"worker")).isOne();
        assertThat(tasks.verifyStorageMigration(task,1,"worker")).isOne();
        assertThat(storageProjects.completeMigration(project,config,dest,0,task,1,"worker")).isPositive();
        assertThat(jdbc.queryForMap("SELECT storage_config_id,object_version_id FROM tb_file_object WHERE id=?",file))
                .containsEntry("storage_config_id",config).containsEntry("object_version_id","old-version");
    }

    @Test void storeOriginalConfigAndFenceMigrationWhileUploadWorkIsOutstanding() throws Exception {
        long id=open();
        assertThat(jdbc.queryForObject("SELECT CAST(payload->>'$.storageConfigId' AS SIGNED) FROM tb_file_operation_task WHERE id=?",Long.class,id)).isEqualTo(config);
        long dest=newConfig(),migration=migration(dest);
        var now=Instant.now();
        assertThat(tasks.claim(migration,0,now,now.plusSeconds(120),"service:test")).isZero();
        // Exercise a migration already claimed and verified before the upgrade.
        jdbc.update("""
                UPDATE tb_file_operation_task SET status='RUNNING',lease_until=CURRENT_TIMESTAMP(6)+INTERVAL 2 MINUTE,
                    claim_version=1,updated_by='service:test',result=JSON_OBJECT('verified',true,'verifiedClaimVersion',1)
                WHERE id=?
                """,migration);
        assertThat(storageProjects.completeMigration(project,config,dest,0,migration,1,"service:test")).isZero();
        recovery.recover();
        assertThat(tasks.selectById(migration).getStatus().name()).isEqualTo("RUNNING");
        jdbc.update("UPDATE tb_file_operation_task SET lease_until=CURRENT_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?",migration);
        recovery.recover();
        assertThat(tasks.selectById(migration).getStatus().name()).isEqualTo("RETRY");
        assertThat(json.readTree(tasks.selectById(migration).getResult()).has("verified")).isFalse();
        call("POST","uploads/"+id+"/abort",null).andExpect(status().isNoContent());
        assertThat(tasks.claim(migration,tasks.selectById(migration).getClaimVersion(),Instant.now(),Instant.now().plusSeconds(120),"service:test")).isOne();
    }
    @Autowired com.ruoyi.aws.mapper.FileOperationTaskMapper tasks;
    @Autowired com.ruoyi.aws.mapper.StorageProjectMapper storageProjects;

    @Test void rejectsInvalidSizesNamesAndMalformedRequestFieldsBeforeContactingStorage() throws Exception {
        for (Object bad : List.of(-1,1.25,"64",true,Long.MAX_VALUE)) {
            var body = upload("ok.zip"); body.put("sizeBytes",bad);
            call("POST","uploads/initiate",body).andExpect(status().isBadRequest());
        }
        for (String name : List.of("../escape.zip","a.zip ")) {
            call("POST","uploads/initiate",upload(name)).andExpect(status().isBadRequest());
        }
        var body = upload("ok.zip"); body.put("contentType",42);
        call("POST","uploads/initiate",body).andExpect(status().isBadRequest());
        verify(s3,never()).open(any(),any(),anyString());
    }

    @Test void opensAnUploadForAnArbitraryExtensionAndMimeCombination() throws Exception {
        when(s3.open(any(),any(),anyString())).thenReturn("remote");
        var body=upload("release.custom"); body.put("contentType","text/html");
        long fileId=data(call("POST","uploads/initiate",body).andExpect(status().isCreated())).path("fileId").asLong();
        assertThat(jdbc.queryForObject("SELECT extension FROM tb_file_object WHERE id=?",String.class,fileId)).isEqualTo("custom");
        assertThat(jdbc.queryForObject("SELECT content_type FROM tb_file_object WHERE id=?",String.class,fileId)).isEqualTo("text/html");
        verify(s3).open(any(),argThat(file->file.getObjectKey().endsWith("/release.custom")),anyString());
    }

    @Test void rejectsNameReservationAndForeignProjectBeforeContactingStorage() throws Exception {
        file(root,"existing.zip");
        call("POST","uploads/initiate",upload("existing.zip")).andExpect(status().isConflict());
        jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=?",user);
        call("POST","uploads/initiate",upload("hidden.zip")).andExpect(status().isNotFound());
    }
}
