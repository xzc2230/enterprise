package com.ruoyi.aws.job;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class AwsBillingJob {
    private final AwsBillingWork work;
    public AwsBillingJob(AwsBillingWork work) { this.work=work; }
    @Scheduled(cron="${aws.billing.cron:0 15 0 * * *}",zone="UTC")
    public void calculate() { work.run("DAY"); work.run("MONTH"); }
    @Scheduled(fixedDelayString="${aws.billing.retry-delay-ms:60000}",initialDelayString="${aws.billing.retry-delay-ms:60000}")
    public void catchUp() { calculate(); }
}
