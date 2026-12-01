package com.ruoyi.aws.job;

import com.ruoyi.aws.service.AwsBillingService;
import com.ruoyi.aws.service.AwsUsageService;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class AwsBillingWork {
    private static final Logger log=LoggerFactory.getLogger(AwsBillingWork.class);
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final AwsUsageService usage;
    private final AwsBillingService bills;
    AwsBillingWork(JdbcTemplate db,PlatformTransactionManager manager,AwsUsageService usage,AwsBillingService bills) {
        this.db=db; this.tx=new TransactionTemplate(manager); this.usage=usage; this.bills=bills;
    }
    record Key(long project,LocalDate start,String kind,int attempts) {}

    public void enqueue() {
        var projects=db.queryForList("""
                SELECT id FROM tb_storage_project WHERE meter_next_day<UTC_DATE() ORDER BY meter_next_day,id LIMIT 100
                """,Long.class);
        for (long project:projects) {
            try {tx.executeWithoutResult(s->enqueue(project));}
            catch (RuntimeException e) {log.warn("Billing enqueue deferred for project {}",project);}
        }
    }
    private void enqueue(long project) {
        var cursor=db.queryForList("""
                SELECT meter_next_day FROM tb_storage_project WHERE id=? AND meter_next_day<UTC_DATE() FOR UPDATE
                """,LocalDate.class,project);
        if (cursor.isEmpty()) return;
        var date=cursor.getFirst();
        queue(project,date,"USAGE",date.plusDays(1).toEpochDay()*86400);
        long due=date.plusDays(1).toEpochDay()*86400+900;
        queue(project,date,"DAY",due);
        if (date.getDayOfMonth()==date.lengthOfMonth()) queue(project,date.withDayOfMonth(1),"MONTH",due);
        db.update("UPDATE tb_storage_project SET meter_next_day=? WHERE id=?",date.plusDays(1),project);
    }
    private void queue(long project,LocalDate date,String kind,long due) {
        db.update("""
                INSERT INTO tb_aws_bill_work(project_id,period_start,kind,due_at) VALUES(?,?,?,FROM_UNIXTIME(?))
                ON DUPLICATE KEY UPDATE attempts=attempts
                """,project,date,kind,due);
    }
    public void run(String kind) {
        List<Key> due=db.query("""
                SELECT w.project_id,w.period_start,w.kind,w.attempts FROM tb_aws_bill_work w WHERE w.kind=?
                  AND w.status IN ('PENDING','RETRY') AND w.due_at<=CURRENT_TIMESTAMP(6)
                  AND (w.kind<>'DAY' OR EXISTS(SELECT 1 FROM tb_aws_bill_work u WHERE u.project_id=w.project_id
                    AND u.period_start=w.period_start AND u.kind='USAGE' AND u.status='DONE'))
                  AND (w.kind<>'MONTH' OR NOT EXISTS(SELECT 1 FROM tb_aws_bill_work d WHERE d.project_id=w.project_id
                    AND d.period_start>=w.period_start AND d.period_start<w.period_start+INTERVAL 1 MONTH
                    AND d.kind='DAY' AND d.status<>'DONE'))
                ORDER BY w.due_at,w.project_id,w.period_start LIMIT 100
                """,(r,n)->new Key(r.getLong(1),r.getObject(2,LocalDate.class),r.getString(3),r.getInt(4)),kind);
        for (Key key:due) {
            try {tx.executeWithoutResult(s->process(key));}
            catch (RuntimeException failure) {
                // Another worker can finish after rollback. Only fail this observed generation.
                int failures=key.attempts()+1;
                int delay=Math.min(3600,30 << Math.min(7,failures-1));
                db.update("""
                        UPDATE tb_aws_bill_work SET attempts=?,status=?,error_code='BILLING_REVIEW_REQUIRED',
                            due_at=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(6))
                        WHERE project_id=? AND period_start=? AND kind=? AND attempts=? AND status IN ('PENDING','RETRY')
                        """,failures,failures>=10?"ALERT":"RETRY",delay,key.project(),key.start(),key.kind(),key.attempts());
                log.warn("Billing work {} for project {} period {} failed on attempt {}",kind,key.project(),key.start(),failures);
            }
        }
    }
    private void process(Key key) {
        if (db.queryForList("""
                SELECT attempts FROM tb_aws_bill_work WHERE project_id=? AND period_start=? AND kind=?
                  AND status IN ('PENDING','RETRY') AND attempts=? AND due_at<=CURRENT_TIMESTAMP(6) FOR UPDATE SKIP LOCKED
                """,Integer.class,key.project(),key.start(),key.kind(),key.attempts()).isEmpty()) return;
        switch(key.kind()) {
            case "USAGE" -> usage.aggregateDaily(key.project(),key.start());
            case "DAY" -> bills.calculateDaily(key.project(),key.start());
            case "MONTH" -> bills.calculateMonthly(key.project(),YearMonth.from(key.start()));
            default -> throw new IllegalArgumentException();
        }
        db.update("UPDATE tb_aws_bill_work SET status='DONE',error_code=NULL WHERE project_id=? AND period_start=? AND kind=?",
                key.project(),key.start(),key.kind());
    }
}
