package com.ruoyi.aws.service;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.mock.mockito.MockBean;
import com.ruoyi.aws.storage.S3ObjectGateway;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AwsFolderServiceTest extends MetadataHttpFixture {
    @MockBean S3ObjectGateway s3;

    @Test void createsTheEmptyMarkerAndRollsBackWhenS3RejectsIt() throws Exception {
        folder(root,"empty");
        String prefix = "merchant/"+merchant+"/project/app/objects/by-folder/";
        verify(s3).createFolderMarker(any(),eq(prefix+"empty/"));
        doThrow(software.amazon.awssdk.services.s3.model.S3Exception.builder().statusCode(403).build())
                .when(s3).createFolderMarker(any(),eq(prefix+"denied/"));
        call("POST","folders",Map.of("projectId",project,"parentId",root,"folderName","denied"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.detail.reason").value("FOLDER_STORAGE_FORBIDDEN"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_folder WHERE project_id=? AND folder_name='denied'",
                Long.class,project)).isZero();
    }
    @Test void recreatedDirectoriesUseTheVisiblePathEvenWhenAnOldFolderHasReservedIt() throws Exception {
        long previous=folder(root,"test3");
        jdbc.update("UPDATE tb_file_folder SET s3_prefix='test3/' WHERE id=?",previous);
        call("DELETE","folders/"+previous,null).andExpect(status().isNoContent());
        long current=folder(root,"test3");
        long nested=folder(current,"assets");
        String prefix="merchant/"+merchant+"/project/app/objects/by-folder/";
        verify(s3,times(2)).createFolderMarker(any(),eq(prefix+"test3/"));
        verify(s3).createFolderMarker(any(),eq(prefix+"test3/assets/"));
        call("GET","folders/"+nested+"/storage-path?projectId="+project,null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value("bucket/"+prefix+"test3/assets/"));
        call("GET","folders/"+root+"/storage-path?projectId="+project,null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value("bucket/"+prefix));
        call("GET","folders/"+previous+"/storage-path?projectId="+project,null).andExpect(status().isNotFound());
    }
    @Test void rejectsDuplicateCycleRootMutationAndCrossProjectMove() throws Exception {
        long a = folder(root,"alpha"), b = folder(a,"beta");
        call("POST","folders",Map.of("projectId",project,"parentId",root,"folderName","Alpha")).andExpect(status().isConflict());
        for (long target : new long[]{a,b})
            call("POST","folders/"+a+"/move",Map.of("targetFolderId",target)).andExpect(status().isConflict());
        call("POST","folders/"+root+"/move",Map.of("targetFolderId",a)).andExpect(status().isConflict());
        call("PUT","folders/"+root,Map.of("folderName","renamed")).andExpect(status().isConflict());
        call("DELETE","folders/"+root,null).andExpect(status().isConflict());
        long foreignRoot = data(createProject(newScopedMerchant(),"second").andExpect(status().isCreated())).get("rootFolderId").asLong();
        call("POST","folders/"+a+"/move",Map.of("targetFolderId",foreignRoot)).andExpect(status().isConflict());
    }

    @Test void rebuildsPathsFromParentIdsAfterMoveAndRename() throws Exception {
        long a = folder(root,"a"), b = folder(a,"b"), c = folder(b,"c"), target = folder(root,"new");
        jdbc.update("UPDATE tb_file_folder SET path_cache='/stale',depth=88 WHERE id IN (?,?,?)",target,b,c);
        call("POST","folders/"+a+"/move",Map.of("targetFolderId",target)).andExpect(status().isOk());
        call("PUT","folders/"+b,Map.of("folderName","renamed")).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT path_cache FROM tb_file_folder WHERE id=?",String.class,c)).isEqualTo("/new/a/renamed/c");
        assertThat(jdbc.queryForObject("SELECT depth FROM tb_file_folder WHERE id=?",Integer.class,c)).isEqualTo(4);
        call("GET","folders/tree?projectId="+project+"&parentId="+a,null).andExpect(jsonPath("$.data[0].id").value(b));
    }

    @Test void folderRestoreIsAtomicAndExcludesEarlierRecycleBatch() throws Exception {
        long a = folder(root,"a"), child = folder(a,"child"), old = file(child,"old"), current = file(child,"current");
        call("DELETE","files/"+old,null).andExpect(status().isNoContent());
        long first = batch(old);
        send("DELETE","folders/"+a,null,"tree").andExpect(status().isNoContent());
        send("DELETE","folders/"+a,null,"tree").andExpect(status().isNoContent());
        long currentBatch = batch(current);
        assertThat(batch(old)).isEqualTo(first).isNotEqualTo(currentBatch);
        long collision = folder(root,"a");
        var restore = Map.of("restore",true,"recycleBatchId",currentBatch);
        call("PUT","folders/"+a,restore).andExpect(status().isConflict());
        call("PUT","folders/"+collision,Map.of("folderName","other")).andExpect(status().isOk());
        call("PUT","folders/"+a,restore).andExpect(status().isOk());
        call("PUT","folders/"+a,restore).andExpect(status().isOk());
        call("GET","files/"+current,null).andExpect(jsonPath("$.data.status").value("AVAILABLE"));
        call("GET","files/"+old,null).andExpect(jsonPath("$.data.status").value("RECYCLED"));
        call("DELETE","folders/"+a,null).andExpect(status().isNoContent());
        call("PUT","folders/"+a,restore).andExpect(status().isConflict());
        long newerBatch = batch(current);
        folder(root,"a");
        var renamed = Map.of("restore",true,"recycleBatchId",newerBatch,"folderName","restored");
        call("PUT","folders/"+a,renamed).andExpect(status().isOk()).andExpect(jsonPath("$.data.folderName").value("restored"));
        call("PUT","folders/"+a,renamed).andExpect(status().isOk());
    }

    @Test void missingScopeAndDisabledProjectBlockWrites() throws Exception {
        long a = folder(root,"one");
        jdbc.update("UPDATE tb_storage_project SET status='DISABLED' WHERE id=?",project);
        call("PUT","folders/"+a,Map.of("folderName","two")).andExpect(status().isConflict());
        jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=?",user);
        call("GET","folders/tree?projectId="+project,null).andExpect(status().isNotFound());
        call("PUT","folders/"+a,Map.of("folderName","two")).andExpect(status().isNotFound());
    }
}
