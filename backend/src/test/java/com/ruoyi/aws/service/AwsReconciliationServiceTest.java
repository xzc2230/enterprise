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
