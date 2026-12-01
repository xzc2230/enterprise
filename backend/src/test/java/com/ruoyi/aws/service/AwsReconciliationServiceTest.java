package com.ruoyi.aws.service;

import com.ruoyi.aws.storage.S3ObjectGateway;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AwsReconciliationServiceTest extends MetadataHttpFixture {
    @Autowired AwsReconciliationService service;
    @MockBean S3ObjectGateway gateway;

    @org.springframework.beans.factory.annotation.Autowired PublicationLocations publications;

    @org.springframework.beans.factory.annotation.Autowired com.ruoyi.aws.mapper.FileObjectMapper files;
    @org.springframework.beans.factory.annotation.Autowired com.ruoyi.aws.mapper.AwsStorageConfigMapper configs;

    @Test void legacyCopyReleasesDatabaseTransactionWhileWriting() {
        long id=file(root,"legacy");
        jdbc.update("UPDATE tb_file_object SET etag='legacy' WHERE id=?",id);
        var inside=new java.util.concurrent.atomic.AtomicBoolean(true);
        when(gateway.publishSnapshot(any(),any(),anyString(),isNull(),anyString(),anyString(),any())).thenAnswer(call->{
            inside.set(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            throw software.amazon.awssdk.core.exception.SdkClientException.create("timeout");
        });
        org.assertj.core.api.Assertions.assertThatThrownBy(()->publications.legacy(gateway,configs.selectById(config),files.selectById(id)))
                .isInstanceOf(software.amazon.awssdk.core.exception.SdkClientException.class);
        assertThat(inside).isFalse();
    }

    @Test void remotePurgeDoesNotHoldDatabaseTransaction() throws Exception {
        long id=file(root,"purge");
        jdbc.update("UPDATE tb_file_object SET etag='owned',object_version_id='version' WHERE id=?",id);
        call("DELETE","files/"+id,null).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNoContent());
        jdbc.update("UPDATE tb_file_object SET status='DELETING' WHERE id=?",id);
        var inside=new java.util.concurrent.atomic.AtomicBoolean(true);
        doAnswer(invocation->{
            inside.set(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            return null;
        }).when(gateway).removePhysical(any(),anyString(),eq("version"),eq("owned"));
        publications.purge(gateway,id,batch(id),"service:test");
        assertThat(inside).isFalse();
    }

    @Test void missingMutableGenerationFailsWithoutDeletingReplacement() {
        var cutoff=Instant.parse("1999-01-01T00:00:00Z");
        long id=file(root,"replaced");
        jdbc.update("UPDATE tb_file_object SET updated_at=FROM_UNIXTIME(?),etag='old' WHERE id=?",cutoff.getEpochSecond(),id);
        when(gateway.recordedObjectExists(any(),argThat(f->f!=null && f.getId()==id)))
                .thenThrow(software.amazon.awssdk.services.s3.model.S3Exception.builder().statusCode(412).build());
        service.reconcileUploading(cutoff);
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE id=?",String.class,id)).isEqualTo("FAILED");
        verify(gateway,never()).removePhysical(any(),any(),any(),any());
    }

    @Test void releaseDatabaseBeforeHeadAndRejectStaleObservation() {
        var cutoff=Instant.parse("1998-01-01T00:00:00Z");
        long id=file(root,"rotate");
        jdbc.update("UPDATE tb_file_object SET updated_at=FROM_UNIXTIME(?) WHERE id=?",cutoff.getEpochSecond(),id);
        var transaction=new java.util.concurrent.atomic.AtomicBoolean(true);
        when(gateway.recordedObjectExists(any(),argThat(f->f!=null && f.getId()==id))).thenAnswer(invocation->{
            transaction.set(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            if (!transaction.get()) jdbc.update("UPDATE tb_aws_storage_config SET config_version=config_version+1 WHERE id=?",config);
            return false;
        });
        service.reconcileUploading(cutoff);
        assertThat(transaction).isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE id=?",String.class,id)).isEqualTo("AVAILABLE");
    }

    @Test void listingDoesNotHideReplacementBehindDeletedFileOrCleanedLocation() {
        var cutoff=Instant.parse("1997-01-01T00:00:00Z");
        long id=file(root,"gone");
        String prefix=jdbc.queryForObject("SELECT root_prefix FROM tb_storage_project WHERE id=?",String.class,project);
        String old=prefix+"/objects/old",snapshot=prefix+"/.file-center/published/old",sourceOnly=prefix+"/objects/source";
        long source=newConfig();
        jdbc.update("""
                INSERT INTO tb_file_publication_location(file_id,storage_config_id,source_storage_config_id,operation_hash,physical_key,physical_etag,read_key,
                    purpose,status,cleanup_scope) VALUES (?,?,?,REPEAT('1',64),?,'source',?,'STAGE','PLANNED','REFERENCE')
                """,id,config,source,sourceOnly,prefix+"/objects/stage");
        jdbc.update("UPDATE tb_file_object SET object_key=?,status='DELETED' WHERE id=?",old,id);
        jdbc.update("""
                INSERT INTO tb_file_publication_location(file_id,storage_config_id,operation_hash,physical_key,physical_etag,read_key,
                    purpose,status,cleanup_scope) VALUES (?,?,REPEAT('0',64),?,'old',?,'INSTALLED','CLEANED','REFERENCE')
                """,id,config,old,snapshot);
        jdbc.update("UPDATE tb_storage_project SET created_at=FROM_UNIXTIME(?) WHERE id=?",cutoff.getEpochSecond(),project);
        when(gateway.inventoryPage(any(),eq(prefix),isNull())).thenReturn(new S3ObjectGateway.InventoryPage(List.of(
                new S3ObjectGateway.InventoryObject(old,cutoff),new S3ObjectGateway.InventoryObject(snapshot,cutoff),new S3ObjectGateway.InventoryObject(sourceOnly,cutoff)),null));
        service.reconcileUploading(cutoff);
        assertThat(jdbc.queryForList("SELECT payload->>'$.key' FROM tb_file_operation_task WHERE project_id=? AND task_type='ORPHAN_REVIEW'",String.class,project))
                .containsExactlyInAnyOrder(old,snapshot,sourceOnly);
    }

    @Test void independentFolderWorkersRetireOnlyOneEligibleLeafAtATime() throws Exception {
        var end=Instant.parse("1991-01-01T00:00:00Z");
        long branch=folder(root,"branch"),left=folder(branch,"left"),right=folder(branch,"right");
        long retained=file(right,"retained");
        call("DELETE","folders/"+branch,null).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNoContent());
        jdbc.update("UPDATE tb_file_folder SET purge_after=FROM_UNIXTIME(?),recycled_at=FROM_UNIXTIME(?)-INTERVAL 30 DAY WHERE project_id=? AND status='RECYCLED'",
                end.getEpochSecond(),end.getEpochSecond(),project);
        try (var executor=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var gate=new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.Callable<Integer> run=()->{gate.await();return service.purgeEligible(end,1).processed();};
            var a=executor.submit(run); var b=executor.submit(run); gate.countDown();
            assertThat(a.get()+b.get()).isOne();
        }
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_folder WHERE id=?",String.class,left)).isEqualTo("DELETED");
        assertThat(jdbc.queryForList("SELECT status FROM tb_file_folder WHERE id IN (?,?)",String.class,branch,right)).containsOnly("RECYCLED");
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE id=?",String.class,retained)).isEqualTo("RECYCLED");
    }

    @Test void retiredSubtreePurgesLeavesBeforeParentsAndRepairsActivePaths() throws Exception {
        var end=Instant.parse("1995-01-01T00:00:00Z");
        long branch=folder(root,"expired"),leaf=folder(branch,"leaf"),active=folder(root,"live");
        call("DELETE","folders/"+branch,null).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNoContent());
        jdbc.update("UPDATE tb_file_folder SET purge_after=FROM_UNIXTIME(?),recycled_at=FROM_UNIXTIME(?)-INTERVAL 30 DAY WHERE project_id=? AND status='RECYCLED'",
                end.getEpochSecond(),end.getEpochSecond(),project);
        jdbc.update("UPDATE tb_file_folder SET path_cache='/wrong',depth=8 WHERE id=?",active);
        service.purgeEligible(end,1);
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_folder WHERE id=?",String.class,leaf)).isEqualTo("DELETED");
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_folder WHERE id=?",String.class,branch)).isEqualTo("RECYCLED");
        service.purgeEligible(end,1);
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_folder WHERE id=?",String.class,branch)).isEqualTo("DELETED");
        service.reconcileUploading(end);
        assertThat(jdbc.queryForObject("SELECT path_cache FROM tb_file_folder WHERE id=?",String.class,active)).isEqualTo("/live");
    }

    @Test void missingPublishedVersionFailsFileAndUnregisteredObjectGoesToReview() {
        Instant cutoff=Instant.parse("2001-01-01T00:00:00Z");
        long id=file(root,"missing");
        jdbc.update("UPDATE tb_file_object SET updated_at=FROM_UNIXTIME(?),published_object_key='published',object_version_id='exact',etag='etag' WHERE id=?",
                cutoff.getEpochSecond(),id);
        jdbc.update("UPDATE tb_storage_project SET created_at=FROM_UNIXTIME(?) WHERE id=?",cutoff.getEpochSecond(),project);
        String prefix=jdbc.queryForObject("SELECT root_prefix FROM tb_storage_project WHERE id=?",String.class,project);
        String orphan=prefix+"/objects/2000/01/unknown";
        when(gateway.inventoryPage(any(),eq(prefix),isNull())).thenReturn(
                new S3ObjectGateway.InventoryPage(List.of(new S3ObjectGateway.InventoryObject(orphan,cutoff.minusSeconds(1))),null));
        when(gateway.recordedObjectExists(any(),argThat(f->f!=null && f.getId()==id))).thenReturn(false);
        service.reconcileUploading(cutoff);
        assertThat(jdbc.queryForMap("SELECT status,failure_kind FROM tb_file_object WHERE id=?",id))
                .containsEntry("status","FAILED").containsEntry("failure_kind","RECONCILIATION");
        assertThat(jdbc.queryForObject("""
                SELECT result->>'$.outcome' FROM tb_file_operation_task
                WHERE project_id=? AND task_type='ORPHAN_REVIEW' AND payload->>'$.key'=?
                """,String.class,project,orphan)).isEqualTo("REVIEW");
        verify(gateway,never()).removePhysical(any(),eq(orphan),any(),any());
    }
}
