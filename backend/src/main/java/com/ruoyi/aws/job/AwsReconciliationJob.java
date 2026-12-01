package com.ruoyi.aws.job;

import com.ruoyi.aws.service.AwsReconciliationService;
import java.time.Duration;
import java.time.Instant;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class AwsReconciliationJob {
    private final AwsReconciliationService service;
    public AwsReconciliationJob(AwsReconciliationService service) { this.service=service; }

    @Scheduled(fixedDelayString="${aws.upload.recovery-delay-ms:15000}",initialDelayString="${aws.upload.recovery-delay-ms:15000}")
    public void reconcile() { service.reconcileUploading(Instant.now().minus(Duration.ofDays(1))); }

    @Scheduled(fixedDelayString="${aws.release.cache-retry-ms:15000}",initialDelayString="${aws.release.cache-retry-ms:15000}")
    public void retry() { service.retryDueOperations(Instant.now(),32); }
}
