package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.AwsValues.BillingItem;
import com.ruoyi.aws.job.AwsBillingWork;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AwsBillContractTest extends MetadataHttpFixture {
    @Autowired AwsBillingService billing;
    @Autowired AwsBillingWork jobs;
    static final LocalDate DAY=LocalDate.of(2025,2,27);
    String region() { return "meter-"+project; }
    void initialize() {
        jdbc.update("UPDATE tb_storage_project SET meter_first_day=?,created_at=FROM_UNIXTIME(?) WHERE id=?",
                DAY,DAY.toEpochDay()*86400,project);
        jdbc.update("UPDATE tb_aws_storage_config SET region=? WHERE id=?",region(),config);
    }
    Map<String,?> rule(BillingItem item,LocalDate from,String price) {
        return Map.of("region",region(),"currency","USD","item",item.name(),"unitSize","1","unitPrice",price,"effectiveFrom",from.toString());
    }
    void rates() throws Exception {
        for (var item:BillingItem.values())
            call("POST","price-rules",rule(item,DAY,"2")).andExpect(status().isCreated());
    }

    @Test void monthlySumRoundsDaysOnceAndRecalcFreezeExportRespectScope() throws Exception {
        initialize(); rates();
        long object=file(root,"bytes");
        jdbc.update("UPDATE tb_file_object SET size_bytes=2500000,meter_available_at=FROM_UNIXTIME(?) WHERE id=?",DAY.toEpochDay()*86400,object);
        var a=billing.calculateDaily(project,DAY);
        assertThat(new java.math.BigDecimal(a.totalAmount())).isEqualByComparingTo("0.01");
        assertThat(billing.calculateDaily(project,DAY)).isEqualTo(a);
        assertThatThrownBy(()->billing.calculateMonthly(project,YearMonth.from(DAY))).isInstanceOf(StorageFailure.class);
        billing.calculateDaily(project,DAY.plusDays(1));
        var month=billing.calculateMonthly(project,YearMonth.from(DAY));
        assertThat(new java.math.BigDecimal(month.totalAmount())).isEqualByComparingTo("0.02");
        assertThat(billing.calculateMonthly(project,YearMonth.from(DAY))).isEqualTo(month);
        String route="bills/"+month.id();
        call("GET",route+"/details",null).andExpect(jsonPath("$.data.items.length()").value(4))
                .andExpect(jsonPath("$.data.disclaimer").value(BillViews.DISCLAIMER));
        for(int i=0;i<2;i++) send("POST","bills/recalculate",Map.of("billId",month.id()),"same")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.estimate").value(true));
        send("POST","bills/recalculate",Map.of("billId",a.id()),"same").andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_aws_bill_audit WHERE bill_id=?",Long.class,month.id())).isOne();
        call("POST","bills/"+a.id()+"/freeze",null).andExpect(status().isConflict());
        call("POST",route+"/freeze",null).andExpect(jsonPath("$.data.status").value("FROZEN"));
        call("POST","bills/recalculate",Map.of("billId",month.id())).andExpect(status().isConflict());
        assertThat(billing.calculateMonthly(project,YearMonth.from(DAY)).totalAmount()).isEqualTo(month.totalAmount());
        call("GET",route+"/export",null).andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("true,"+BillViews.DISCLAIMER)));
        jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=?",user);
        for (var path:new String[]{route,route+"/details",route+"/export"})
            call("GET",path,null).andExpect(status().isNotFound());
        call("GET","bills",null).andExpect(jsonPath("$.data.total").value(0)).andExpect(jsonPath("$.data.estimate").value(true));
        call("POST",route+"/freeze",null).andExpect(status().isNotFound());
    }

    @Test void failedPeriodIsDurableAndRetriesWithNewlyAvailableRates() throws Exception {
        initialize();
        jdbc.update("INSERT INTO tb_aws_bill_work(project_id,period_start,kind) VALUES(?,?,'USAGE')",project,DAY);
        jobs.run("USAGE");
        assertThat(work()).isEqualTo("RETRY");
        rates();
        call("POST","price-rules",rule(BillingItem.STORAGE_GB_DAY,DAY.plusDays(1),"3")).andExpect(status().isConflict());
        jdbc.update("UPDATE tb_aws_bill_work SET due_at=CURRENT_TIMESTAMP(6) WHERE project_id=?",project);
        jobs.run("USAGE");
        assertThat(work()).isEqualTo("DONE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_usage_daily WHERE project_id=?",Long.class,project)).isEqualTo(4);
    }

    @Test void delayedCalculationsUseHistoricalRegionAndCurrencyAndSerializeConcurrentWorkers() throws Exception {
        initialize();
        LocalDate feb=DAY.plusDays(1), mar=feb.plusDays(1);
        String historical="prior-"+project;
        jdbc.update("UPDATE tb_storage_project SET meter_prior_regions=JSON_OBJECT(?,?) WHERE id=?",mar.toString(),historical,project);
        jdbc.update("UPDATE tb_file_operation_task SET effective_month=? WHERE project_id=? AND task_type='CURRENCY_CHANGE'",feb.withDayOfMonth(1),project);
        jdbc.update("""
                INSERT INTO tb_file_operation_task(merchant_no,project_id,task_type,operation,subject_id,key_hash,payload_hash,
                    payload,status,effective_month,currency,created_by,updated_by)
                VALUES(?, ?,'CURRENCY_CHANGE','schedule','service:test',SHA2('next',256),SHA2('next',256),
                    JSON_OBJECT(),'SUCCEEDED',?,'JPY','seed','seed')
                """,merchant,project,mar);
        for (var item:BillingItem.values()) {
            for (String currency:new String[]{"USD","JPY"}) {
                boolean old=currency.equals("USD");
                jdbc.update("""
                        INSERT INTO tb_billing_price_rule(region,item,currency,effective_from,effective_to,unit_size,unit_price,created_by,updated_by)
                        VALUES(?,?,?,?,?,1,1,'seed','seed')
                        """,old?historical:region(),item.name(),currency,old?feb:mar,old?mar:null);
            }
        }
        var start=new java.util.concurrent.CountDownLatch(1);
        try (var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<BillViews.Bill> calc=()->{ start.await(); return billing.calculateDaily(project,feb); };
            var first=pool.submit(calc);
            var second=pool.submit(calc);
            start.countDown();
            var historicalBill=first.get(15,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(second.get(15,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(historicalBill);
            assertThat(historicalBill.currency()).isEqualTo("USD");
        }
        assertThat(billing.calculateDaily(project,mar).currency()).isEqualTo("JPY");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_usage_daily WHERE project_id=?",Long.class,project)).isEqualTo(8);
    }

    String work() { return jdbc.queryForObject("SELECT status FROM tb_aws_bill_work WHERE project_id=? AND kind='USAGE'",String.class,project); }
}
