package com.ruoyi.aws.job;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class AwsUsageAggregationJob {
    private final AwsBillingWork work;
    public AwsUsageAggregationJob(AwsBillingWork work) { this.work=work; }
    @Scheduled(cron="${aws.usage.cron:0 0 0 * * *}",zone="UTC")
    public void aggregate() { work.enqueue(); work.run("USAGE"); }
    @Scheduled(fixedDelayString="${aws.billing.retry-delay-ms:60000}",initialDelayString="${aws.billing.retry-delay-ms:60000}")
    public void catchUp() { aggregate(); }
}
