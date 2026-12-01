package com.ruoyi.aws.job;

import com.ruoyi.aws.service.AwsReconciliationService;
import java.time.Instant;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class AwsRecyclePurgeJob {
    private final AwsReconciliationService service;
    public AwsRecyclePurgeJob(AwsReconciliationService service) { this.service=service; }

    @Scheduled(fixedDelayString="${aws.recycle.purge-delay-ms:3600000}",initialDelayString="${aws.recycle.purge-delay-ms:3600000}")
    public void purge() { service.purgeEligible(Instant.now(),32); }
}
