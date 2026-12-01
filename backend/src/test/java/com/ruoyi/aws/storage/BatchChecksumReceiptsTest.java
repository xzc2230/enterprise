package com.ruoyi.aws.storage;

import com.ruoyi.aws.domain.FileObject;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import com.ruoyi.aws.service.ProjectHttpFixture;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.*;

class BatchChecksumReceiptsTest extends ProjectHttpFixture {
    @Autowired BatchChecksumReceipts receipts;
    @Autowired AwsStorageConfigMapper configs;

    @Test void competingReportObservationsCannotReplaceTheCommittedReceipt() throws Exception {
        var project=created();
        jdbc.update("""
                INSERT INTO tb_file_object(project_id,folder_id,storage_config_id,display_name,object_key,origin,size_bytes,sha256,status,created_by,updated_by)
                VALUES (?,?,?,'probe','test/objects/job','S3',1,REPEAT('a',64),'UPLOADING','actor','actor')
                """,project.get("id").asLong(),project.get("rootFolderId").asLong(),config);
        var f=new FileObject();
        f.setId(jdbc.queryForObject("SELECT id FROM tb_file_object WHERE project_id=?",Long.class,project.get("id").asLong()));
        var c=configs.selectById(config);
        var barrier=new CyclicBarrier(2);
        var original=new BatchChecksumReceipts.Artifact("manifest.json",null,"tag",16L,1L,"a".repeat(64));
        var replacement=new BatchChecksumReceipts.Artifact("manifest.json",null,"tag",16L,1L,"b".repeat(64));
        try (var workers=Executors.newVirtualThreadPerTaskExecutor()) {
            var submissions=List.of(original,replacement).stream().map(candidate->(Callable<Boolean>)()->{
                barrier.await();
                try { receipts.seal(f,c,"nonce","MANIFEST",candidate); return true; }
                catch (S3ObjectGateway.UnprovenVersion mismatch) { return false; }
            }).toList();
            var outcomes=workers.invokeAll(submissions);
            assertThat(List.of(outcomes.getFirst().get(),outcomes.getLast().get())).containsExactlyInAnyOrder(true,false);
        }
        var winner=receipts.read(f,c,"nonce","MANIFEST",BatchChecksumReceipts.Artifact.class);
        assertThat(winner).isIn(original,replacement);
        receipts.seal(f,c,"nonce","MANIFEST",winner);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_checksum_receipt WHERE file_id=?",Long.class,f.getId())).isOne();
    }
}
