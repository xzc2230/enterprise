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
import org.springframework.stereotype.Component;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import java.util.concurrent.*;
import org.springframework.transaction.support.*;
import java.util.*;

@Component
public class ReleaseCacheEvictions implements AutoCloseable {
    private static final Logger LOG=LoggerFactory.getLogger(ReleaseCacheEvictions.class);
    private static final String TYPE="CACHE_EVICT";
    private static final String DUE="""
            task_type='CACHE_EVICT' AND operation IN ('release.evict','legacy.config.evict','legacy.merchant.evict') AND
            ((status IN ('PENDING','RETRY') AND (next_retry_at IS NULL OR next_retry_at<=FROM_UNIXTIME(?)))
              OR (status='RUNNING' AND lease_until<=CURRENT_TIMESTAMP(6)))
            """;
    private final FileOperationTaskMapper tasks;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final VersionCacheService cache;
    private final ExecutorService worker=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(32),
            Thread.ofPlatform().daemon().name("release-cache-outbox-",0).factory());
    private final TaskLeases leases;

    ReleaseCacheEvictions(FileOperationTaskMapper tasks,JdbcTemplate jdbc,ObjectMapper json,
                          VersionCacheService cache,TaskLeases leases) {
        this.leases=leases;
        this.tasks=tasks;
        this.jdbc=jdbc;
        this.json=json;
        this.cache=cache;
    }

    void enqueue(VersionRelease release) {
        var task=newTask(release.getMerchantNo(),MetadataAccess.actor(),
                Map.of("platform",release.getPlatform(),"channel",release.getChannel()));
        task.setOperation("release.evict");
        task.setProjectId(release.getProjectId());
        task.setBusinessId(release.getId());
        schedule(task,tasks.insert(task));
    }

    public void enqueueLegacyConfig(String merchant,String platform,String channel) {
        enqueueLegacy(merchant,"legacy.config.evict",Map.of("platform",platform,"channel",channel));
    }

    public void enqueueLegacyMerchant(String merchant) {
        enqueueLegacy(merchant,"legacy.merchant.evict",Map.of());
    }

    private void enqueueLegacy(String merchant,String operation,Map<String,String> dimensions) {
        String actor=com.ruoyi.auth.security.LoginUser.current().map(user->"user:"+user.userId()).orElse("service:legacy-version-admin");
        var task=newTask(merchant,actor,dimensions);
        task.setOperation(operation);
        schedule(task,tasks.insertLegacyCacheEviction(task));
    }

    private FileOperationTask newTask(String merchant,String actor,Map<String,String> dimensions) {
        var task=new FileOperationTask();
        task.setTaskType(TYPE);
        task.setMerchantNo(merchant);
        task.setSubjectId(actor);
        task.setCreatedBy(actor);
        task.setKeyHash(MetadataAccess.hash(UUID.randomUUID().toString()));
        try {
            task.setPayload(json.writeValueAsString(dimensions));
        } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
        task.setPayloadHash(MetadataAccess.hash(task.getPayload()));
        task.setStatus(TaskStatus.PENDING);
        return task;
    }

    private void schedule(FileOperationTask task,int inserted) {
        if (inserted!=1) throw StorageFailure.releaseConflict();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status!=STATUS_COMMITTED) return;
                try { worker.execute(()->deliver(task.getId(),java.time.Instant.now())); }
                catch (RejectedExecutionException busy) { /* The bounded periodic poll also picks up committed rows. */ }
            }
        });
    }

    @Override public void close() { worker.shutdownNow(); }

    void retry() {
        retry(java.time.Instant.now(),32);
    }
    int retry(java.time.Instant now,int limit) {
        var due=jdbc.queryForList("SELECT id FROM tb_file_operation_task WHERE "+DUE+" ORDER BY id LIMIT ?",
                Long.class,MaintenanceJournal.epoch(now),limit);
        due.forEach(id->deliver(id,now));
        return due.size();
    }

    private record Claim(long version,int attempts,String merchant,String operation,String platform,String channel) {}
    private void deliver(long id,java.time.Instant now) {
        // The connection-scoped mutex survives a slow Redis scan or delayed heartbeat.
        // In particular a contender must not advance the generation while this delivery is still live.
        try (var connection=Objects.requireNonNull(jdbc.getDataSource()).getConnection()) {
            if (!mutex(connection,id,true)) return;
            try {
                connection.setAutoCommit(true);
                var session=new JdbcTemplate(new SingleConnectionDataSource(connection,true));
                deliverExclusive(session,id,now);
            }
            finally { mutex(connection,id,false); }
        } catch (java.sql.SQLException | RuntimeException failure) {
            LOG.warn("Release cache task {} remains available for recovery",id);
        }
    }

    private static boolean mutex(java.sql.Connection connection,long id,boolean acquire) throws java.sql.SQLException {
        String key="CONCAT('fc-cache-',LEFT(SHA2(DATABASE(),256),16),'-',?)";
        String sql=acquire?"SELECT GET_LOCK("+key+",0)":"SELECT RELEASE_LOCK("+key+")";
        try (var statement=connection.prepareStatement(sql)) {
            statement.setLong(1,id);
            try (var row=statement.executeQuery()) { return row.next() && row.getInt(1)==1; }
        }
    }

    private Claim claim(JdbcTemplate session,long id,java.time.Instant now) {
        int exhausted=session.update("""
                UPDATE tb_file_operation_task SET status='ALERT',lease_until=NULL,next_retry_at=NULL,
                claim_version=claim_version+1,error_summary='Version cache invalidation attempt limit reached'
                WHERE id=? AND attempts>=10 AND
                """+DUE,id,MaintenanceJournal.epoch(now));
        if (exhausted>0) {
            LOG.error("CACHE_EVICT task {} exhausted its delivery attempts",id);
            return null;
        }
        int rows=session.update("""
                UPDATE tb_file_operation_task SET status='RUNNING', attempts=attempts+1, claim_version=claim_version+1,
                lease_until=CURRENT_TIMESTAMP(6)+INTERVAL 30 SECOND WHERE id=? AND attempts<10 AND
                """+DUE,id,MaintenanceJournal.epoch(now));
        if (rows==0) return null;
        return session.queryForObject("""
                SELECT claim_version,attempts,merchant_no,operation,payload->>'$.platform',payload->>'$.channel'
                FROM tb_file_operation_task WHERE id=?
                """,(rs,n)->new Claim(rs.getLong(1),rs.getInt(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6)),id);
    }

    private void deliverExclusive(JdbcTemplate session,long id,java.time.Instant now) {
        var claim=claim(session,id,now);
        if (claim==null) return;
        // Claim, heartbeat and completion use the mutex-owning session in autocommit mode.
        // A canceled timer may already be running: serialize its last query before returning this connection.
        var active=new java.util.concurrent.atomic.AtomicBoolean(true);
        Runnable heartbeat=()->{
            synchronized(active) {
                if (active.get()) MetadataAccess.changed(session.update("""
                        UPDATE tb_file_operation_task SET lease_until=CURRENT_TIMESTAMP(6)+INTERVAL 30 SECOND
                        WHERE id=? AND claim_version=? AND status='RUNNING'
                        """,id,claim.version()));
            }
        };
        boolean delivered;
        try {
            delivered=leases.keepAlive(heartbeat,30,()->{
                if ("legacy.merchant.evict".equals(claim.operation())) cache.evictAllClientVersionsByMerchant(claim.merchant());
                else cache.evictClientVersion(claim.merchant(),claim.platform(),claim.channel());
                return true;
            });
        } catch (RuntimeException failure) {
            delivered=false;
            LOG.warn("Cache invalidation deferred for release task {}",id);
        } finally {
            synchronized(active) { active.set(false); }
        }
        String outcome=delivered?"SUCCEEDED":claim.attempts()>=10?"ALERT":"RETRY";
        String summary=delivered?null:"Version cache invalidation failed";
        long delay=Math.min(3600,30L<<Math.min(7,claim.attempts()-1));
        int updated=session.update("""
                UPDATE tb_file_operation_task SET status=?,lease_until=NULL,error_summary=?,
                next_retry_at=IF(?='RETRY',TIMESTAMPADD(SECOND,?,FROM_UNIXTIME(?)),NULL)
                WHERE id=? AND claim_version=? AND status='RUNNING'
                """,outcome,summary,outcome,delay,MaintenanceJournal.epoch(now),id,claim.version());
        if (updated==1 && "ALERT".equals(outcome)) LOG.error("CACHE_EVICT task {} reached its retry limit",id);
    }
}
