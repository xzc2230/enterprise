package com.ruoyi.aws.mapper;

import org.apache.ibatis.annotations.*;
import java.util.List;

public interface StorageProbeMapper {
    record Root(Long id, String prefix, long bindingVersion) {}

    @Select("""
        SELECT id, root_prefix AS prefix, binding_version FROM tb_storage_project
        WHERE storage_config_id=#{id} AND id>#{after} ORDER BY id LIMIT 33
        """)
    List<Root> roots(@Param("id") long id, @Param("after") long after);

    @Insert("""
        INSERT INTO tb_storage_probe_review(storage_config_id,journal_nonce,entry_nonce,actor,evidence)
        VALUES(#{id},#{journal},#{entry},#{actor},CAST(#{evidence} AS JSON))
        ON DUPLICATE KEY UPDATE journal_nonce=VALUES(journal_nonce)
        """)
    int archiveProbe(@Param("id") long id,@Param("journal") String journal,@Param("entry") String entry,
                     @Param("actor") String actor,@Param("evidence") String evidence);

    @Select("SELECT CAST(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3))*1000 AS SIGNED)")
    long nowMillis();

    @Select("SELECT JSON_EXTRACT(read_probe_progress,#{path}) FROM tb_aws_storage_config WHERE id=#{id}")
    String readCheckpoint(@Param("id") long id,@Param("path") String path);

    // Per-actor JSON CAS retains other readers' checkpoints. The first new-generation write drops stale cursors.
    @Update("""
        UPDATE tb_aws_storage_config SET read_probe_progress=
          IF(#{next} IS NULL,JSON_REMOVE(read_probe_progress,#{path}),
            JSON_SET(IF(CAST(read_probe_progress->>'$.generation' AS SIGNED)=#{version},read_probe_progress,
                        JSON_OBJECT('generation',#{version},'users',JSON_OBJECT())),#{path},CAST(#{next} AS JSON)))
        WHERE id=#{id} AND config_version=#{version} AND probe_cleanup IS NULL
          AND JSON_EXTRACT(read_probe_progress,#{path}) <=> CAST(#{expected} AS JSON)
          AND SHA2(CAST(JSON_ARRAY(provider,verified_account_id,region,bucket,endpoint,path_style_access,kms_key_id)
                    AS CHAR CHARACTER SET utf8mb4),256)=#{fingerprint}
        """)
    int advanceRead(@Param("id") long id,@Param("version") long version,@Param("fingerprint") String fingerprint,
                    @Param("path") String path,@Param("expected") String expected,@Param("next") String next);

    // Compare the complete observed JSON, including nonce, owner, revision, state and destination.
    @Update("""
        UPDATE tb_aws_storage_config SET probe_cleanup=CAST(#{next} AS JSON),probe_progress=CAST(#{progress} AS JSON),
            last_test_result=#{summary},last_test_time=UTC_TIMESTAMP(6)
        WHERE id=#{id} AND config_version=#{version} AND
        SHA2(CAST(JSON_ARRAY(provider,verified_account_id,region,bucket,endpoint,path_style_access,kms_key_id) AS CHAR CHARACTER SET utf8mb4),256)=#{fingerprint}
        AND (#{live}=false OR CAST(probe_cleanup->>'$.expiresAt' AS SIGNED)>CAST(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3))*1000 AS SIGNED))
        AND probe_cleanup <=> CAST(#{expected} AS JSON) AND probe_progress <=> CAST(#{expectedProgress} AS JSON)
        """)
    int replace(@Param("id") long id,@Param("version") long version,@Param("fingerprint") String fingerprint,
                @Param("expected") String expected,@Param("expectedProgress") String expectedProgress,
                @Param("live") boolean live,@Param("next") String next,@Param("progress") String progress,@Param("summary") String summary);
}
