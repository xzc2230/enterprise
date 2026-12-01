package com.ruoyi.aws.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.aws.domain.AwsValues.TaskStatus;
import com.ruoyi.aws.domain.FileOperationTask;
import com.ruoyi.aws.domain.VersionRelease;
import com.ruoyi.aws.mapper.FileOperationTaskMapper;
import com.ruoyi.version.service.VersionCacheService;
import org.slf4j.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.*;
import java.util.*;

@Component
class ReleaseCacheEvictions {
    private static final Logger LOG=LoggerFactory.getLogger(ReleaseCacheEvictions.class);
    private static final String TYPE="CACHE_EVICT";
    private static final String DUE="""
            task_type='CACHE_EVICT' AND operation='release.evict' AND
            ((status IN ('PENDING','RETRY') AND (next_retry_at IS NULL OR next_retry_at<=CURRENT_TIMESTAMP(6)))
              OR (status='RUNNING' AND lease_until<=CURRENT_TIMESTAMP(6)))
            """;
    private final FileOperationTaskMapper tasks;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final VersionCacheService cache;
    private final TransactionTemplate tx;

    ReleaseCacheEvictions(FileOperationTaskMapper tasks,JdbcTemplate jdbc,ObjectMapper json,
                          VersionCacheService cache,PlatformTransactionManager manager) {
        this.tasks=tasks;
        this.jdbc=jdbc;
        this.json=json;
        this.cache=cache;
        tx=new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    void enqueue(VersionRelease release) {
        var task=new FileOperationTask();
        task.setTaskType(TYPE);
        task.setOperation("release.evict");
        task.setSubjectId(MetadataAccess.actor());
        task.setCreatedBy(MetadataAccess.actor());
        task.setProjectId(release.getProjectId());
        task.setMerchantNo(release.getMerchantNo());
        task.setBusinessId(release.getId());
        task.setKeyHash(MetadataAccess.hash(UUID.randomUUID().toString()));
        try {
            task.setPayload(json.writeValueAsString(Map.of("platform",release.getPlatform(),"channel",release.getChannel())));
        } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
        task.setPayloadHash(MetadataAccess.hash(task.getPayload()));
        task.setStatus(TaskStatus.PENDING);
        if (tasks.insert(task)!=1) throw StorageFailure.releaseConflict();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { deliver(task.getId()); }
        });
    }

    @Scheduled(fixedDelayString="${aws.release.cache-retry-ms:15000}",initialDelayString="${aws.release.cache-retry-ms:15000}")
    void retry() {
        jdbc.queryForList("SELECT id FROM tb_file_operation_task WHERE "+DUE+" ORDER BY id LIMIT 32",Long.class)
                .forEach(this::deliver);
    }

    private record Claim(long version,String merchant,String platform,String channel) {}
    private void deliver(long id) {
        try {
            var claim=tx.execute(status->{
                int rows=jdbc.update("""
                        UPDATE tb_file_operation_task SET status='RUNNING', attempts=attempts+1, claim_version=claim_version+1,
                        lease_until=CURRENT_TIMESTAMP(6)+INTERVAL 30 SECOND WHERE id=? AND
                        """+DUE,id);
                if (rows==0) return null;
                return jdbc.queryForObject("""
                        SELECT claim_version,merchant_no,payload->>'$.platform',payload->>'$.channel'
                        FROM tb_file_operation_task WHERE id=?
                        """,(rs,n)->new Claim(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4)),id);
            });
            if (claim==null) return;
            boolean delivered;
            try {
                cache.evictClientVersion(claim.merchant(),claim.platform(),claim.channel());
                delivered=true;
            } catch (RuntimeException failure) {
                delivered=false;
                LOG.warn("Cache invalidation deferred for release task {}",id);
            }
            String outcome=delivered?"SUCCEEDED":"RETRY";
            tx.executeWithoutResult(status->jdbc.update("""
                    UPDATE tb_file_operation_task SET status=?,lease_until=NULL,
                    next_retry_at=IF(?='RETRY',CURRENT_TIMESTAMP(6)+INTERVAL 15 SECOND,NULL)
                    WHERE id=? AND claim_version=? AND status='RUNNING'
                    """,outcome,outcome,id,claim.version()));
        } catch (RuntimeException failure) {
            LOG.warn("Release cache task {} remains available for recovery ({})",id,failure.getClass().getSimpleName());
        }
    }
}
