package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Dedicated task kinds keep reconciliation claims separate from migration and upload ownership. */
@Component
class MaintenanceJournal {
    static final String ACTOR="service:file-maintenance";
    enum Kind { FILE_PURGE, OBJECT_CHECK, OBJECT_SCAN }
    record Target(long project,long business,long batch) {}
    record Claim(long id,long project,long business,int attempts,long generation,JsonNode payload,JsonNode result) {}
    record Outcome(String status,String reason,String result,Instant next) {
        static Outcome finished() { return new Outcome("SUCCEEDED",null,null,null); }
        static Outcome review(String reason) { return new Outcome("ALERT",reason,"{\"outcome\":\"REVIEW\"}",null); }
    }
    interface Operation { Outcome apply(Claim claim); }
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    final TransactionTemplate tx;
    private final TaskLeases leases;

    MaintenanceJournal(JdbcTemplate jdbc,ObjectMapper json,PlatformTransactionManager manager,TaskLeases leases) {
        this.leases=leases;
        this.jdbc=jdbc;
        this.json=json;
        tx=new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    static BigDecimal epoch(Instant time) {
        return time==null?null:BigDecimal.valueOf(time.getEpochSecond()).add(BigDecimal.valueOf(time.getNano()/1000,6));
    }

    List<Target> findNew(Kind kind,Instant cutoff,int limit) {
        String sql=switch(kind) {
            case FILE_PURGE -> """
                    SELECT p.id,f.id,f.recycle_batch_id FROM tb_file_object f JOIN tb_storage_project p ON p.id=f.project_id
                    WHERE p.status='ENABLED' AND f.status IN ('RECYCLED','DELETING') AND f.purge_after<=FROM_UNIXTIME(?)
                      AND f.recycled_at+INTERVAL 30 DAY<=FROM_UNIXTIME(?) AND f.recycle_batch_id IS NOT NULL
                      AND NOT EXISTS (SELECT 1 FROM tb_version_release_file rf WHERE rf.project_id=p.id AND rf.file_id=f.id AND rf.active)
                      AND NOT EXISTS (SELECT 1 FROM tb_file_operation_task t WHERE t.project_id=p.id AND t.task_type='FILE_PURGE'
                            AND t.business_id=f.id AND t.payload->>'$.batch'=f.recycle_batch_id)
                    """;
            case OBJECT_CHECK -> """
                    SELECT p.id,f.id,0 FROM tb_file_object f JOIN tb_storage_project p ON p.id=f.project_id
                    WHERE p.status='ENABLED' AND f.origin='S3' AND f.status='AVAILABLE' AND f.updated_at<=FROM_UNIXTIME(?)
                      AND NOT EXISTS (SELECT 1 FROM tb_file_operation_task t WHERE t.project_id=p.id AND t.task_type='OBJECT_CHECK' AND t.business_id=f.id)
                    """;
            case OBJECT_SCAN -> """
                    SELECT p.id,p.id,0 FROM tb_storage_project p WHERE p.status='ENABLED' AND p.created_at<=FROM_UNIXTIME(?)
                      AND NOT EXISTS (SELECT 1 FROM tb_file_operation_task t WHERE t.project_id=p.id AND t.task_type='OBJECT_SCAN')
                    """;
        };
        sql+="""
                 AND NOT EXISTS (SELECT 1 FROM tb_file_operation_task freeze WHERE freeze.project_id=p.id
                    AND freeze.task_type='STORAGE_MIGRATE' AND freeze.status='RUNNING'
                    AND (freeze.lease_until>CURRENT_TIMESTAMP(6) OR freeze.result->>'$.verified'='true'))
                 ORDER BY 2 LIMIT ?
                """;
        var time=epoch(cutoff);
        Object[] args=kind==Kind.FILE_PURGE?new Object[]{time,time,limit}:new Object[]{time,limit};
        return jdbc.query(sql,(r,i)->new Target(r.getLong(1),r.getLong(2),r.getLong(3)),args);
    }

    boolean lockProject(long project) {
        return !jdbc.queryForList("SELECT id FROM tb_storage_project WHERE id=? AND status='ENABLED' FOR UPDATE SKIP LOCKED",
                Long.class,project).isEmpty();
    }

    void enqueue(Kind kind,Target target) {
        insert(target.project,target.business,kind.name(),target.business+":"+target.batch,
                json.createObjectNode().put("batch",target.batch).toString(),"PENDING",null);
    }

    void orphan(long project,long config,long binding,com.ruoyi.aws.storage.S3ObjectGateway.InventoryObject object) {
        var data=json.createObjectNode().put("storageConfigId",config).put("bindingVersion",binding).put("key",object.key())
                .put("modifiedAt",object.modifiedAt().toString()).put("etag",object.etag()).put("size",object.size()).toString();
        insert(project,project,"ORPHAN_REVIEW",data,data,"ALERT","{\"outcome\":\"REVIEW\"}");
    }

    private void insert(long project,long business,String kind,String identity,String payload,String status,String result) {
        jdbc.update("""
                INSERT INTO tb_file_operation_task(merchant_no,project_id,task_type,operation,subject_id,business_id,
                    key_hash,payload_hash,payload,status,result,created_by,updated_by)
                SELECT merchant_no,id,?,?,?, ?,SHA2(?,256),SHA2(?,256),?,?,?,?,? FROM tb_storage_project WHERE id=?
                ON DUPLICATE KEY UPDATE id=tb_file_operation_task.id
                """,kind,kind,ACTOR,business,identity,payload,payload,status,result,ACTOR,ACTOR,project);
    }

    int run(Kind kind,Instant now,int limit,Operation operation) {
        int processed=0;
        for (;processed<limit;processed++) {
            var claim=tx.execute(status->claim(kind,now));
            if (claim==null) break;
            Outcome outcome;
            if (claim.attempts>10) outcome=new Outcome("ALERT","Maintenance attempt limit reached",null,null);
            else try {
                outcome=leases.whileOwned(claim.id,claim.generation,300,()->operation.apply(claim));
            } catch (com.ruoyi.aws.storage.S3ObjectGateway.UnprovenVersion uncertain) {
                outcome=Outcome.review("Storage ownership requires review");
            } catch (RuntimeException failure) {
                boolean exhausted=claim.attempts>=10;
                long delay=Math.min(3600,30L<<(claim.attempts-1));
                outcome=new Outcome(exhausted?"ALERT":"RETRY","Maintenance operation failed",
                        claim.result.isNull()?null:claim.result.toString(),exhausted?null:now.plusSeconds(delay));
            }
            finish(claim,outcome);
        }
        return processed;
    }

    Outcome finish(Claim claim,Outcome outcome) {
        int changed=jdbc.update("""
                    UPDATE tb_file_operation_task SET status=?,attempts=IF(?='SUCCEEDED' AND ? IS NOT NULL,0,LEAST(attempts,10)),
                      error_summary=?,result=?,next_retry_at=FROM_UNIXTIME(?),lease_until=NULL
                    WHERE id=? AND claim_version=? AND status='RUNNING' AND lease_until>CURRENT_TIMESTAMP(6)
                    """,outcome.status,outcome.status,epoch(outcome.next),outcome.reason,outcome.result,
                    epoch(outcome.next),claim.id,claim.generation);
            if (changed==1 && "ALERT".equals(outcome.status))
                LoggerFactory.getLogger(MaintenanceJournal.class).warn("Maintenance task {} requires attention",claim.id);
        return outcome;
    }

    void fence(Claim claim) {
        leases.renew(claim.id,claim.generation,300);
    }

    void pin(Claim claim,JsonNode identity) {
        fence(claim);
        jdbc.update("UPDATE tb_file_operation_task SET payload=JSON_SET(payload,'$.observation',CAST(? AS JSON)) WHERE id=?",
                identity.toString(),claim.id);
    }

    private Claim claim(Kind kind,Instant now) {
        var claims=jdbc.query("""
                SELECT id,project_id,business_id,attempts,claim_version,payload,result FROM tb_file_operation_task
                WHERE task_type=? AND operation=? AND ((status IN ('PENDING','RETRY') AND (next_retry_at IS NULL OR next_retry_at<=FROM_UNIXTIME(?)))
                  OR (status='SUCCEEDED' AND next_retry_at<=FROM_UNIXTIME(?)) OR (status='RUNNING' AND lease_until<=CURRENT_TIMESTAMP(6)))
                ORDER BY COALESCE(next_retry_at,occurred_at),id LIMIT 1 FOR UPDATE SKIP LOCKED
                """,(r,i)->new Claim(r.getLong(1),r.getLong(2),r.getLong(3),r.getInt(4)+1,r.getLong(5)+1,
                        parse(r.getString(6)),parse(r.getString(7))),kind.name(),kind.name(),epoch(now),epoch(now));
        if (claims.isEmpty()) return null;
        var claim=claims.getFirst();
        jdbc.update("""
                UPDATE tb_file_operation_task SET status='RUNNING',claim_version=?,attempts=LEAST(?,10),
                    lease_until=CURRENT_TIMESTAMP(6)+INTERVAL 5 MINUTE WHERE id=?
                """,claim.generation,claim.attempts,claim.id);
        return claim;
    }

    private JsonNode parse(String value) {
        if(value==null) return json.nullNode();
        try { return json.readTree(value); }
        catch(com.fasterxml.jackson.core.JsonProcessingException invalid) { throw new IllegalStateException("Invalid maintenance receipt"); }
    }
}
