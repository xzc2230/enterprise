package com.ruoyi.aws.job;

import com.ruoyi.aws.service.AwsReconciliationService;
import com.ruoyi.aws.service.MetadataHttpFixture;
import com.ruoyi.aws.storage.S3ObjectGateway;
import java.time.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AwsRecyclePurgeJobTest extends MetadataHttpFixture {
    static final Instant END=Instant.parse("2003-02-01T00:00:00Z");
    @Autowired AwsReconciliationService service;
    @MockBean S3ObjectGateway gateway;

    long recycled(String name) throws Exception {
        long id=file(root,name);
        call("DELETE","files/"+id,null).andExpect(status().isNoContent());
        jdbc.update("UPDATE tb_file_object SET recycled_at=FROM_UNIXTIME(?),purge_after=FROM_UNIXTIME(?),etag='owned',object_version_id='version' WHERE id=?",
                END.minus(Duration.ofDays(30)).getEpochSecond(),END.getEpochSecond(),id);
        return id;
    }
    String state(long id) {
        return jdbc.queryForObject("SELECT status FROM tb_file_object WHERE id=?",String.class,id);
    }

    @Test void twoWorkersClaimFileOnceAtExactRetentionBoundary() throws Exception {
        long id=recycled("one");
        long batch=batch(id);
        AtomicInteger calls=new AtomicInteger();
        doAnswer(invocation->{
            calls.incrementAndGet();
            jdbc.update("UPDATE tb_file_object SET status='DELETED' WHERE id=? AND status='DELETING'",id);
            return null;
        }).when(gateway).purgePublished(eq(id),eq(batch),anyString(),any(),any());
        service.purgeEligible(END.minus(Duration.ofDays(1)),8);
        service.purgeEligible(END.minusNanos(1000),8);
        assertThat(state(id)).isEqualTo("RECYCLED");
        try(var workers=Executors.newFixedThreadPool(2)) {
            CountDownLatch start=new CountDownLatch(1);
            Callable<Object> run=()->{ start.await(); return service.purgeEligible(END,8); };
            var left=workers.submit(run);
            var right=workers.submit(run);
            start.countDown();
            left.get(20,TimeUnit.SECONDS);
            right.get(20,TimeUnit.SECONDS);
        }
        assertThat(calls.get()).isOne();
        assertThat(state(id)).isEqualTo("DELETED");
    }

    @Test void purgeRetryBacksOffAndStopsAtTenWithSafeError() throws Exception {
        long id=recycled("outage");
        doThrow(new IllegalStateException("credential=private")).when(gateway).purgePublished(eq(id),anyLong(),anyString(),any(),any());
        Instant due=END;
        for(int attempt=1;attempt<=10;attempt++) {
            service.purgeEligible(due,8);
            var row=jdbc.queryForMap("SELECT status,attempts,error_summary FROM tb_file_operation_task WHERE task_type='FILE_PURGE' AND business_id=?",id);
            assertThat(row.get("attempts")).isEqualTo(attempt);
            assertThat(row.get("status")).isEqualTo(attempt==10?"ALERT":"RETRY");
            assertThat((String)row.get("error_summary")).doesNotContain("private").hasSizeLessThanOrEqualTo(512);
            assertThat(state(id)).isEqualTo("DELETING");
            if(attempt<10) {
                due=due.plusSeconds(Math.min(3600,30L<<(attempt-1)));
                service.purgeEligible(due.minusSeconds(1),8);
            }
        }
        service.purgeEligible(due.plusSeconds(4000),8);
        verify(gateway,times(10)).purgePublished(eq(id),anyLong(),anyString(),any(),any());
    }
}
