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
    @Autowired AwsMultipartUploadService service;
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
        assertThat(objectKey).matches("merchant/"+merchant+"/project/app/objects/[0-9]{4}/[0-9]{2}/[a-f0-9-]{36}");
        Identity head=identity(null);
        when(s3.complete(any(),any(),any(),anyList(),anyLong())).thenReturn(head);
        when(s3.head(any(),any(),eq("v1"))).thenReturn(head);
        when(batchChecksum.start(any(),any(),eq(head),eq(nonce))).thenReturn("job-123");
        when(batchChecksum.poll(any(),any(),eq(head),eq(nonce),eq("job-123"))).thenReturn(SHA);
        jdbc.update("UPDATE sys_role_permission rp JOIN sys_user_role ur ON ur.role_id=rp.role_id SET rp.permission='aws:file:upload' WHERE ur.user_id=?",user);
        send("POST",path+"/complete",finish,"finish").andExpect(status().isAccepted()).andExpect(header().string("Retry-After","15"));
        send("POST",path+"/complete",finish,"finish").andExpect(status().isAccepted());
        verifyNoInteractions(batchChecksum);
        var actor=new LoginUser(user,"test",Set.of());
        service.advance(session,actor);
        service.advance(session,actor);
        var ready=data(send("POST",path+"/complete",finish,"finish").andExpect(status().isOk()));
        assertThat(ready.path("status").asText()).isEqualTo("AVAILABLE");
        verify(batchChecksum).start(any(),any(),any(),any());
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

    @Test void revokingAnOwnerDoesNotStrandAnExpiredUpload() throws Exception {
        long id=open();
        jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=?",user);
        jdbc.update("UPDATE tb_file_operation_task SET next_retry_at=CURRENT_TIMESTAMP(6) WHERE id=?",id);
        call("POST","uploads/"+id+"/parts/sign",Map.of("partNumber",1)).andExpect(status().isNotFound());
        recovery.recover();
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
        createProject(merchant,"also").andExpect(status().isCreated());
        String sign="uploads/"+session+"/parts/sign";
        call("POST",sign,Map.of("partNumber",1)).andExpect(status().isOk());
        jdbc.update("UPDATE tb_aws_storage_config SET config_version=config_version+1 WHERE id=?",config);
        call("POST",sign,Map.of("partNumber",1)).andExpect(status().isConflict());
        jdbc.update("UPDATE tb_file_operation_task SET next_retry_at=CURRENT_TIMESTAMP(6) WHERE id=?",session);
        recovery.recover();
        verify(s3).abort(any(),any(),eq("remote"));
    }

    @Test void rejectsInvalidSizesNamesTypesAndCoercedNumbersBeforeContactingStorage() throws Exception {
        for (Object bad : List.of(-1,1.25,"64",true,Long.MAX_VALUE)) {
            var body = upload("ok.zip"); body.put("sizeBytes",bad);
            call("POST","uploads/initiate",body).andExpect(status().isBadRequest());
        }
        for (String name : List.of("../escape.zip","a.exe","a.zip ")) {
            call("POST","uploads/initiate",upload(name)).andExpect(status().isBadRequest());
        }
        var body = upload("ok.zip"); body.put("contentType","text/html");
        call("POST","uploads/initiate",body).andExpect(status().isBadRequest());
    }

    @Test void rejectsNameReservationAndForeignProjectBeforeContactingStorage() throws Exception {
        file(root,"existing.zip");
        call("POST","uploads/initiate",upload("existing.zip")).andExpect(status().isConflict());
        jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=?",user);
        call("POST","uploads/initiate",upload("hidden.zip")).andExpect(status().isNotFound());
    }
}
