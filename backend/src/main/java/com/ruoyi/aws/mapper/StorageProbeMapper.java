package com.ruoyi.aws.mapper;

import org.apache.ibatis.annotations.*;
import java.util.List;

/** One recoverable write at a time per configuration, including a configuration awaiting its first project. */
public interface StorageProbeMapper {
    record Root(Long id, String prefix, long bindingVersion) {}
    record Pending(String key, String nonce, String root, Long projectId, String accountId, String pathMonth) {}

    @Select("""
        SELECT id, root_prefix AS prefix, binding_version FROM tb_storage_project
        WHERE storage_config_id=#{id} ORDER BY id LIMIT 33
        """)
    List<Root> roots(long id);

    String JOURNAL = """
        JSON_OBJECT('status','CLEANUP_PENDING','configId',#{id},'projectId',#{root.id},'root',#{root.prefix},
          'key',#{key},'nonce',#{nonce},'pathMonth',#{month},'owner',#{owner},'subject',#{actor},'requestId',#{requestId},'accountId',#{account},
          'createdAt',UTC_TIMESTAMP(6),'expiresAt',TIMESTAMPADD(SECOND,90,UTC_TIMESTAMP(6)),
          'acknowledgedVersion',NULL,'versions',JSON_ARRAY(),'deleteMarkers',JSON_ARRAY())
        """;
    String LIVE = " AND probe_cleanup->>'$.owner'=#{owner} AND CAST(probe_cleanup->>'$.expiresAt' AS DATETIME(6)) > UTC_TIMESTAMP(6) ";

    @Update("""
        UPDATE tb_aws_storage_config SET last_test_result='CLEANUP_PENDING',probe_cleanup=
        """ + JOURNAL + """
         WHERE id=#{id} AND config_version=#{version} AND (probe_cleanup IS NULL OR
          (probe_cleanup->>'$.owner'=#{owner} AND CAST(probe_cleanup->>'$.expiresAt' AS DATETIME(6)) > UTC_TIMESTAMP(6)))
        """)
    int begin(@Param("id") long id,@Param("version") long version,@Param("root") Root root,
              @Param("key") String key,@Param("nonce") String nonce,@Param("owner") String owner,
              @Param("actor") String actor,@Param("requestId") String requestId,@Param("account") String account,@Param("month") String month);

    @Update("""
        UPDATE tb_aws_storage_config SET probe_cleanup=JSON_SET(probe_cleanup,'$.owner',#{owner},
          '$.expiresAt',TIMESTAMPADD(SECOND,90,UTC_TIMESTAMP(6)),'$.requestId',#{requestId})
        WHERE id=#{id} AND CAST(probe_cleanup->>'$.expiresAt' AS DATETIME(6)) <= UTC_TIMESTAMP(6)
        """)
    int reclaim(@Param("id") long id,@Param("owner") String owner,@Param("requestId") String requestId);

    @Select("""
        SELECT probe_cleanup->>'$.key' AS `key`,probe_cleanup->>'$.nonce' AS nonce,
          probe_cleanup->>'$.root' AS root,
          CAST(NULLIF(probe_cleanup->>'$.projectId','null') AS UNSIGNED) AS project_id,
          probe_cleanup->>'$.accountId' AS account_id, probe_cleanup->>'$.pathMonth' AS path_month
        FROM tb_aws_storage_config WHERE id=#{id} AND probe_cleanup IS NOT NULL
        """)
    Pending pending(long id);

    @Update("UPDATE tb_aws_storage_config SET probe_cleanup=JSON_SET(probe_cleanup,'$.acknowledgedVersion',#{value}) WHERE id=#{id}" + LIVE)
    int acknowledge(@Param("id") long id,@Param("owner") String owner,@Param("value") String value);

    @Update("""
        UPDATE tb_aws_storage_config SET probe_cleanup=JSON_SET(probe_cleanup,'$.versions',CAST(#{versions} AS JSON),
           '$.deleteMarkers',CAST(#{markers} AS JSON)) WHERE id=#{id}
        """ + LIVE)
    int observe(@Param("id") long id,@Param("owner") String owner,@Param("versions") String versions,@Param("markers") String markers);

    @Update("""
        UPDATE tb_aws_storage_config SET probe_cleanup=NULL,last_test_time=UTC_TIMESTAMP(6),last_test_result=#{outcome}
        WHERE id=#{id}
        """ + LIVE)
    int finish(@Param("id") long id,@Param("owner") String owner,@Param("outcome") String outcome);

    @Update("""
        UPDATE tb_aws_storage_config SET probe_cleanup=JSON_SET(probe_cleanup,'$.expiresAt',UTC_TIMESTAMP(6))
        WHERE id=#{id} AND probe_cleanup->>'$.owner'=#{owner}
        """)
    int release(@Param("id") long id,@Param("owner") String owner);
}
