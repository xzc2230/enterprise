package com.ruoyi.aws.service;

import java.util.concurrent.*;
import java.util.function.Supplier;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Keeps a committed claim live without retaining a transaction during provider calls. */
@Component
class TaskLeases implements AutoCloseable {
    private final JdbcTemplate db;
    private final ScheduledExecutorService timer=Executors.newScheduledThreadPool(2,
            Thread.ofPlatform().daemon().name("file-task-renew-",0).factory());

    private final org.springframework.transaction.support.TransactionTemplate independent;
    TaskLeases(JdbcTemplate db,org.springframework.transaction.PlatformTransactionManager manager) {
        this.db=db;
        independent=new org.springframework.transaction.support.TransactionTemplate(manager);
        independent.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    <T> T whileOwned(long id,long generation,int seconds,Supplier<T> delivery) {
        return keepAlive(()->independent.executeWithoutResult(status->renew(id,generation,seconds)),seconds,delivery);
    }

    <T> T keepAlive(Runnable renew,int seconds,Supplier<T> delivery) {
        renew.run();
        long interval=Math.max(1,seconds/3);
        var future=timer.scheduleWithFixedDelay(()->{
            try { renew.run(); }
            catch (RuntimeException unavailable) {
                LoggerFactory.getLogger(TaskLeases.class).warn("Could not renew a provider delivery claim");
            }
        },interval,interval,TimeUnit.SECONDS);
        try { return delivery.get(); }
        finally { future.cancel(false); }
    }

    void renew(long id,long generation,int seconds) {
        if (db.update("""
                UPDATE tb_file_operation_task SET lease_until=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(6))
                WHERE id=? AND status='RUNNING' AND claim_version=? AND lease_until>CURRENT_TIMESTAMP(6)
                """,seconds,id,generation)!=1) throw StorageFailure.metadataConflict();
    }

    @Override public void close() { timer.shutdownNow(); }
}
