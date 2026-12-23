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

    @Test void permanentDirectoryDeletionQueuesFilesAndRemovesMarkersAfterFiles() throws Exception {
        long parent=folder(root,"obsolete"),child=folder(parent,"empty");
        long fileId=file(child,"file.txt");
        String prefix="merchant/"+merchant+"/project/app/objects/by-folder/obsolete/";
        call("DELETE","folders/"+parent+"?permanent=true",null)
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isAccepted());
        assertThat(files.selectById(fileId).getStatus()).isEqualTo(com.ruoyi.aws.domain.AwsValues.FileStatus.DELETING);
        long recycleBatch=files.selectById(fileId).getRecycleBatchId();
        call("GET","recycle-bin?projectId="+project,null)
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.total").value(0));
        call("PUT","folders/"+parent,java.util.Map.of("restore",true,"recycleBatchId",recycleBatch))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());

        doAnswer(invocation->{
            files.finalizeDeletion(project,fileId,recycleBatch,"fixture");
            return null;
        }).when(gateway).purgePublished(eq(fileId),eq(recycleBatch),anyString(),any(),any());
        service.retryDueOperations(Instant.now().plusSeconds(2),32);
        var order=inOrder(gateway);
        order.verify(gateway).purgePublished(eq(fileId),eq(recycleBatch),anyString(),any(),any());
        order.verify(gateway).removeFolderMarker(any(),eq(prefix+"empty/"));
        order.verify(gateway).removeFolderMarker(any(),eq(prefix));
        assertThat(jdbc.queryForList("SELECT status FROM tb_file_folder WHERE id IN (?,?)",String.class,parent,child))
                .containsOnly("DELETED");
    }

    @Test void staleLegacyVerifierCannotQuarantineInstalledSuccessor() throws Exception {
        long id=file(root,"late-verifier");
        jdbc.update("UPDATE tb_file_object SET etag='source' WHERE id=?",id);
        var route=configs.selectById(config);
        var hint=files.selectById(id);
        var verifying=new java.util.concurrent.CountDownLatch(1);
        var resume=new java.util.concurrent.CountDownLatch(1);
        var attempts=new java.util.concurrent.atomic.AtomicInteger();
        when(gateway.publishSnapshot(any(),any(),anyString(),isNull(),anyString(),anyString(),any()))
                .thenAnswer(call->new S3ObjectGateway.Publication(call.getArgument(5),null,"write"));
        when(gateway.verifySnapshot(any(),any(),any(),anyString())).thenAnswer(call->{
            if (attempts.incrementAndGet()==1) {
                verifying.countDown();
                if (!resume.await(20,java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("successor timed out");
                throw new S3ObjectGateway.UnprovenVersion();
            }
            return call.getArgument(2);
        });
        try (var executor=java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var old=executor.submit(()->publications.legacy(gateway,route,hint));
            try {
                assertThat(verifying.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                jdbc.update("UPDATE tb_file_publication_location SET maintenance_until=CURRENT_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE file_id=?",id);
                var installed=publications.legacy(gateway,route,hint);
                assertThat(files.selectById(id).getPublishedObjectKey()).isEqualTo(installed.key());
            } finally { resume.countDown(); }
            org.assertj.core.api.Assertions.assertThatThrownBy(old::get).hasCauseInstanceOf(S3ObjectGateway.UnprovenVersion.class);
        }
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_publication_location WHERE file_id=? AND purpose='LEGACY'",String.class,id)).isEqualTo("READY");
    }

    @Test void lateLegacyResponseKeepsItsReceiptWithoutReopeningSuccessorReview() throws Exception {
        long id=file(root,"late-writer");
        jdbc.update("UPDATE tb_file_object SET etag='source' WHERE id=?",id);
        when(gateway.publishSnapshot(any(),any(),anyString(),isNull(),anyString(),anyString(),any())).thenAnswer(call->{
            // Simulate the successor that already took the expired maintenance lease while the S3 write was pending.
            jdbc.update("""
                    UPDATE tb_file_publication_location SET maintenance_generation=maintenance_generation+1,
                        maintenance_until=CURRENT_TIMESTAMP(6)+INTERVAL 5 MINUTE,status='REVIEW' WHERE file_id=?
                    """,id);
            return new S3ObjectGateway.Publication(call.getArgument(5),null,"late-write");
        });
        org.assertj.core.api.Assertions.assertThatThrownBy(()->publications.legacy(gateway,configs.selectById(config),files.selectById(id)))
                .isInstanceOf(RuntimeException.class);
        assertThat(jdbc.queryForMap("""
                SELECT status,read_etag,response_generation,maintenance_generation FROM tb_file_publication_location WHERE file_id=?
                """,id)).containsEntry("status","REVIEW").containsEntry("read_etag","late-write")
                .containsEntry("response_generation",1L).containsEntry("maintenance_generation",2L);
        assertThat(files.selectById(id).getPublishedObjectKey()).isNull();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void blockedLegacyBacklogCannotFillTheHealthyRecoveryPage(boolean frozen) throws Exception {
        for (int i=0;i<32;i++) seedLegacyPlan(file(root,"blocked-"+i));
        if (frozen) jdbc.update("""
                INSERT INTO tb_file_operation_task(merchant_no,project_id,task_type,operation,subject_id,key_hash,payload_hash,
                    payload,status,lease_until,result,created_by,updated_by) VALUES (?,?,'STORAGE_MIGRATE','migration','service:test',SHA2(UUID(),256),
                    SHA2('',256),JSON_OBJECT(),'RUNNING',CURRENT_TIMESTAMP(6)-INTERVAL 1 HOUR,JSON_OBJECT('verified',true),'test','test')
                """,merchant,project);
        else jdbc.update("UPDATE tb_storage_project SET status='DISABLED' WHERE id=?",project);
        var healthy=data(createProject(newScopedMerchant(),"healthy").andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated()));
        project=healthy.get("id").asLong();
        long id=file(healthy.get("rootFolderId").asLong(),"recover");
        seedLegacyPlan(id);
        when(gateway.publishSnapshot(any(),any(),anyString(),isNull(),anyString(),anyString(),any()))
                .thenAnswer(call->new S3ObjectGateway.Publication(call.getArgument(5),null,"write"));
        when(gateway.verifySnapshot(any(),any(),any(),anyString())).thenAnswer(call->call.getArgument(2));
        publications.recoverLegacy(gateway);
        assertThat(files.selectById(id).getPublishedObjectKey()).isNotNull();
    }

    private void seedLegacyPlan(long id) {
        jdbc.update("UPDATE tb_file_object SET etag='source' WHERE id=?",id);
        var row=files.selectById(id);
        new org.springframework.transaction.support.TransactionTemplate(transactionManager).executeWithoutResult(tx->
                publications.plan(row,config,PublicationLocations.Purpose.LEGACY,null,null,row.getObjectKey(),null,"source",S3ObjectGateway.legacySnapshotKey(row)));
    }

    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;

    @Test void folderRetiresOnlyCanceledUploadsWhoseCleanupFinished() throws Exception {
        long finished=folder(root,"aborted"),failed=folder(root,"cleaned"),pending=folder(root,"cleanup"),owned=folder(root,"owned");
        for(long parent:new long[]{finished,failed,pending,owned}) {
            long id=file(parent,"upload");
            jdbc.update("UPDATE tb_file_object SET status='FAILED',failure_kind='UPLOAD' WHERE id=?",id);
            jdbc.update("""
                    INSERT INTO tb_file_operation_task(merchant_no,project_id,task_type,operation,subject_id,business_id,key_hash,payload_hash,
                        payload,status,result,created_by,updated_by) VALUES (?,?,'UPLOAD_INIT','UPLOAD_INIT','service:test',?,SHA2(UUID(),256),
                        SHA2('',256),JSON_OBJECT(),?,JSON_OBJECT('stage',?),'test','test')
                    """,merchant,project,id,parent==pending?"RETRY":"SUCCEEDED",parent==pending?"CLEANUP":parent==failed?"FAILED":"ABORTED");
            if(parent==owned) jdbc.update("""
                    INSERT INTO tb_file_publication_location(file_id,storage_config_id,operation_hash,physical_key,physical_etag,read_key,
                        purpose,status,cleanup_scope) VALUES (?,?,SHA2(UUID(),256),'source','tag','copy','UPLOAD','PLANNED','FILE_CONTENT')
                    """,id,config);
            call("DELETE","folders/"+parent,null).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNoContent());
        }
        var end=Instant.parse("1990-01-01T00:00:00Z");
        jdbc.update("UPDATE tb_file_folder SET purge_after=FROM_UNIXTIME(?),recycled_at=FROM_UNIXTIME(?)-INTERVAL 30 DAY WHERE project_id=? AND status='RECYCLED'",
                end.getEpochSecond(),end.getEpochSecond(),project);
        service.purgeEligible(end,20);
        assertThat(jdbc.queryForList("SELECT status FROM tb_file_folder WHERE id IN (?,?)",String.class,finished,failed)).containsExactly("DELETED","DELETED");
        assertThat(jdbc.queryForList("SELECT status FROM tb_file_folder WHERE id IN (?,?)",String.class,pending,owned)).containsOnly("RECYCLED");
    }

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
