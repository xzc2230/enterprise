package com.ruoyi.aws.service;

import org.junit.jupiter.api.Test;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

class UploadVerificationExecutorTest {
    @Test void boundsQueueAndDeduplicatesSessionsWithoutLosingRecoveryEligibility() throws Exception {
        try(var worker=new UploadVerificationExecutor(1,1)) {
            var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var completed=new CountDownLatch(2);
            assertThat(worker.submit(1,()->{entered.countDown();try{release.await(5,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}completed.countDown();})).isTrue();
            assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(worker.submit(1,()->{})).isFalse();
            assertThat(worker.submit(2,completed::countDown)).isTrue();
            assertThat(worker.submit(3,()->{})).isFalse();
            release.countDown();assertThat(completed.await(5,TimeUnit.SECONDS)).isTrue();
            var retried=new CountDownLatch(1);assertThat(worker.submit(3,retried::countDown)).isTrue();assertThat(retried.await(5,TimeUnit.SECONDS)).isTrue();
        }
    }
    @Test void failureDoesNotStrandTheSessionInTheDeduplicationSet() throws Exception {
        try(var worker=new UploadVerificationExecutor(1,1)) {
            var failed=new CountDownLatch(1);worker.submit(1,()->{failed.countDown();throw new IllegalStateException("provider secret");});
            assertThat(failed.await(5,TimeUnit.SECONDS)).isTrue();
            var success=new CountDownLatch(1);
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);boolean submitted=false;
            while(!submitted&&System.nanoTime()<end){submitted=worker.submit(1,success::countDown);Thread.yield();}
            assertThat(submitted).isTrue();assertThat(success.await(5,TimeUnit.SECONDS)).isTrue();
        }
    }
}
