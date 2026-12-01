package com.ruoyi.aws.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.domain.FileObject;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
class BatchChecksumReceipts {
    record Job(String id,String previous,String bucket,String account,String role,String input,String inputVersion,String inputTag,String reports,String servicePrincipal) {}
    record Artifact(String key,String version,String etag,long length,long modifiedMillis,String sha256) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    BatchChecksumReceipts(JdbcTemplate jdbc,ObjectMapper json) { this.jdbc=jdbc; this.json=json; }

    <T> T read(FileObject f,AwsStorageConfig c,String nonce,String slot,Class<T> type) {
        var values=jdbc.query("""
                SELECT CAST(evidence AS CHAR) FROM tb_file_checksum_receipt WHERE file_id=? AND storage_config_id=? AND nonce=? AND artifact=?
                """,(rs,i)->rs.getString(1),f.getId(),c.getId(),nonce,slot);
        if (values.isEmpty()) return null;
        try { return json.readValue(values.getFirst(),type); }
        catch (com.fasterxml.jackson.core.JsonProcessingException malformed) { throw new S3ObjectGateway.UnprovenVersion(); }
    }

    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void seal(FileObject f,AwsStorageConfig c,String nonce,String slot,Object evidence) {
        jdbc.update("""
                INSERT INTO tb_file_checksum_receipt(file_id,storage_config_id,nonce,artifact,evidence) VALUES(?,?,?,?,CAST(? AS JSON))
                ON DUPLICATE KEY UPDATE file_id=VALUES(file_id)
                """,f.getId(),c.getId(),nonce,slot,json.valueToTree(evidence).toString());
        if (!Objects.equals(evidence,read(f,c,nonce,slot,evidence.getClass()))) throw new S3ObjectGateway.UnprovenVersion();
    }
}
