package com.ruoyi.aws.service;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.ruoyi.aws.mapper.FileObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AwsFileRecycleTest extends MetadataHttpFixture {
    @org.springframework.boot.test.mock.mockito.MockBean com.ruoyi.aws.storage.S3ObjectGateway s3;
    @Autowired FileObjectMapper files;

    long reference(long id, String state) {
        String number = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO tb_version_release(release_no,project_id,merchant_no,platform,channel,release_type,version,status,created_by,updated_by)
                VALUES (?,?,?,'android','stable','package','1',?,'seed','seed')
                """,number,project,merchant,state);
        long release = jdbc.queryForObject("SELECT id FROM tb_version_release WHERE release_no=?",Long.class,number);
        jdbc.update("""
                INSERT INTO tb_version_release_file(release_id,file_id,file_role,project_id,sort_order,required_flag,created_by,updated_by)
                VALUES (?,?,'PACKAGE',?,0,true,'seed','seed')
                """,release,id,project);
        return release;
    }

    @Test void publishedReferencesBlockEntireSubtreeAndHistoricalLinksPreventPhysicalDeletion() throws Exception {
        long parent = folder(root,"release"), id = file(parent,"one"), other = file(parent,"two");
        long release = reference(id,"PUBLISHED");
        reference(id,"OFFLINE");
        call("DELETE","files/"+id,null).andExpect(status().isConflict());
        call("DELETE","folders/"+parent,null).andExpect(status().isConflict());
        assertThat(files.selectById(other).getStatus().name()).isEqualTo("AVAILABLE");
        jdbc.update("UPDATE tb_version_release SET status='OFFLINE' WHERE id=?",release);
        call("DELETE","files/"+id,null).andExpect(status().isNoContent());
        var row = files.selectById(id);
        assertThat(row.getPurgeAfter()).isEqualTo(row.getRecycledAt().plusSeconds(30L*86400));
        call("GET","files/"+id,null).andExpect(jsonPath("$.data.references.length()").value(2));
        assertThat(files.beginPurge(project,id,batch(id),row.getPurgeAfter(),"worker")).isZero();
        jdbc.update("UPDATE tb_version_release_file SET active=false,unlinked_at=NOW(6),unlinked_by='seed' WHERE file_id=?",id);
        assertThat(files.beginPurge(project,id,batch(id),row.getRecycledAt(),"worker")).isZero();
        assertThat(files.beginPurge(project,id,batch(id),row.getPurgeAfter(),"worker")).isOne();
    }

    @Test void restoreRejectsCollisionExpiredBatchAndStaleReplay() throws Exception {
        long id = file(root,"name"), other = file(root,"other");
        String route = "files/"+id;
        send("DELETE",route,null,null).andExpect(status().isBadRequest());
        send("DELETE",route,null,"same").andExpect(status().isNoContent());
        long batch = batch(id);
        send("DELETE",route,null,"same").andExpect(status().isNoContent());
        send("DELETE","files/"+other,null,"same").andExpect(status().isConflict());
        call("GET","recycle-bin?projectId="+project,null).andExpect(jsonPath("$.data.items[0].recycleBatchId").value(batch));
        call("POST",route+"/restore",Map.of()).andExpect(status().isBadRequest());
        file(root,"name");
        call("POST",route+"/restore",Map.of("recycleBatchId",batch)).andExpect(status().isConflict());
        long dest = folder(root,"new");
        var restore = Map.of("recycleBatchId",batch,"targetFolderId",dest);
        call("POST",route+"/restore",restore).andExpect(status().isOk());
        call("POST",route+"/restore",restore).andExpect(status().isOk());
        call("DELETE",route,null).andExpect(status().isNoContent());
        call("POST",route+"/restore",restore).andExpect(status().isConflict());
        jdbc.update("UPDATE tb_file_object SET purge_after=NOW(6) WHERE id=?",id);
        call("POST",route+"/restore",Map.of("recycleBatchId",batch(id))).andExpect(status().isConflict());
    }

    @Test void recycleReceiptRetainsMembershipAndRestoreAuditAcrossBatches() throws Exception {
        long parent = folder(root,"docs"), id = file(parent,"notes");
        call("DELETE","folders/"+parent,null).andExpect(status().isNoContent());
        long oldBatch = batch(id);
        call("PUT","folders/"+parent,Map.of("restore",true,"recycleBatchId",oldBatch)).andExpect(status().isOk());
        call("DELETE","folders/"+parent,null).andExpect(status().isNoContent());
        var result = json.readTree(jdbc.queryForObject("SELECT result FROM tb_file_operation_task WHERE id=?",String.class,oldBatch));
        assertThat(result.path("files").get(0)).isNotNull();
        assertThat(result.get("files").get(0).asLong()).isEqualTo(id);
        assertThat(result.get("folders").get(0).asLong()).isEqualTo(parent);
        assertThat(result.path("restoredBy").asText()).isEqualTo("user:"+user);
        assertThat(result.path("restoredAt").asText()).isNotBlank();
    }

    @Test void migrationFreezeRejectsAllMutationsButPermitsReading() throws Exception {
        long parent = folder(root,"one"), id = file(parent,"document"), recycled = file(root,"old");
        call("DELETE","files/"+recycled,null).andExpect(status().isNoContent());
        jdbc.update("""
                INSERT INTO tb_file_operation_task(merchant_no,project_id,task_type,operation,subject_id,key_hash,payload_hash,
                    payload,status,lease_until,created_by,updated_by)
                VALUES (?,?,'STORAGE_MIGRATE','migration','service:test',REPEAT('a',64),REPEAT('b',64),
                    JSON_OBJECT(),'RUNNING',NOW(6)+INTERVAL 1 HOUR,'test','test')
                """,merchant,project);
        call("GET","files/"+id,null).andExpect(status().isOk());
        call("PUT","files/"+id+"/rename",Map.of("displayName","changed")).andExpect(status().isConflict());
        call("POST","files/"+id+"/move",Map.of("targetFolderId",root)).andExpect(status().isConflict());
        call("DELETE","files/"+id,null).andExpect(status().isConflict());
        call("POST","files/"+recycled+"/restore",Map.of("recycleBatchId",batch(recycled))).andExpect(status().isConflict());
        call("POST","folders",Map.of("projectId",project,"parentId",root,"folderName","two")).andExpect(status().isConflict());
        call("PUT","folders/"+parent,Map.of("folderName","other")).andExpect(status().isConflict());
        call("POST","folders/"+parent+"/move",Map.of("targetFolderId",root)).andExpect(status().isConflict());
        call("DELETE","folders/"+parent,null).andExpect(status().isConflict());
        assertThat(files.selectById(id).getDisplayName()).isEqualTo("document");
    }

    @Test void renameMoveAndReadsPreserveObjectIdentityAndScope() throws Exception {
        long id = file(root,"original");
        String key = files.selectById(id).getObjectKey();
        long parent = folder(root,"target");
        call("PUT","files/"+id+"/rename",Map.of("displayName","new")).andExpect(status().isOk());
        call("POST","files/"+id+"/move",Map.of("targetFolderId",parent)).andExpect(status().isOk());
        assertThat(files.selectById(id).getObjectKey()).isEqualTo(key);
        long otherRoot = data(createProject(newScopedMerchant(),"second").andExpect(status().isCreated())).get("rootFolderId").asLong();
        call("POST","files/"+id+"/move",Map.of("targetFolderId",otherRoot)).andExpect(status().isConflict());
        assertThat(files.selectById(id).getFolderId()).isEqualTo(parent);
        call("GET","files?projectId="+project+"&folderId="+parent+"&search=ne",null)
                .andExpect(jsonPath("$.data.items[0].displayName").value("new")).andExpect(jsonPath("$.data.total").value(1));
        jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=?",user);
        var hidden = call("GET","files/"+id,null).andExpect(status().isNotFound()).andReturn().getResponse();
        var absent = call("GET","files/"+Long.MAX_VALUE,null).andExpect(status().isNotFound()).andReturn().getResponse();
        assertThat(json.readTree(hidden.getContentAsByteArray()).get("message"))
                .isEqualTo(json.readTree(absent.getContentAsByteArray()).get("message"));
        call("DELETE","files/"+id,null).andExpect(status().isNotFound());
    }
}
