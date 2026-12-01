package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.AwsValues.BillingItem;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AwsBillReviewTest extends MetadataHttpFixture {
    static final java.time.LocalDate END = java.time.LocalDate.of(2025, 2, 28);
    @Autowired AwsUsageService usage;
    @Autowired AwsBillingService billing;

    void setupPeriod() {
        jdbc.update("UPDATE tb_storage_project SET meter_first_day=?,created_at=FROM_UNIXTIME(?) WHERE id=?",
                END,END.minusMonths(2).toEpochDay()*86400,project);
        jdbc.update("UPDATE tb_aws_storage_config SET region=? WHERE id=?","review-"+project,config);
        for (var item:BillingItem.values()) jdbc.update("""
                INSERT INTO tb_billing_price_rule(region,item,currency,effective_from,unit_size,unit_price,created_by,updated_by)
                VALUES(?,?,'USD',?,1,1,'seed','seed')
                ""","review-"+project,item.name(),END.minusDays(1));
    }
    long open() {
        jdbc.update("""
                INSERT INTO tb_project_bill(project_id,period_type,period_start,period_end,currency,status,total_amount,created_by,updated_by)
                VALUES(?,'DAY',?,?,'USD','OPEN',0,'seed','seed')
                """,project,END,END.plusDays(1));
        return jdbc.queryForObject("SELECT id FROM tb_project_bill WHERE project_id=?",Long.class,project);
    }
    @Test void upgradedProjectClosesItsFirstPartialMonth() {
        setupPeriod();
        var daily=billing.calculateDaily(project,END);
        assertThat(billing.calculateMonthly(project,YearMonth.from(END)).totalAmount()).isEqualTo(daily.totalAmount());
    }

    @Test void oldWriterTerminalRowsRequireEvidenceForEarlierCloseAndAllowVerifiedRepair() {
        setupPeriod();
        long file=file(root,"old-client");
        long cutoff=END.plusDays(1).toEpochDay()*86400;
        for (String terminal:new String[]{"FAILED","DELETING","DELETED"}) {
            jdbc.update("""
                    UPDATE tb_file_object SET status=?,failure_kind=?,created_at=FROM_UNIXTIME(?),updated_at=FROM_UNIXTIME(?),
                      meter_available_at=NULL,meter_ended_at=NULL WHERE id=?
                    """,terminal,terminal.equals("FAILED")?"RECONCILIATION":null,cutoff-100,cutoff+1,file);
            assertThatThrownBy(()->usage.aggregateDaily(project,END)).isInstanceOf(StorageFailure.class);
        }
        jdbc.update("UPDATE tb_file_object SET meter_available_at=FROM_UNIXTIME(?),meter_ended_at=FROM_UNIXTIME(?) WHERE id=?",
                cutoff-10,cutoff+1,file);
        assertThat(usage.aggregateDaily(project,END).items().stream().filter(r->r.getUsageType()==BillingItem.STORAGE_GB_DAY)
                .findFirst().orElseThrow().getRawQuantity()).isEqualTo(10);
    }

    @Test void terminalUpperBoundIsRelativeToEachCutoff() {
        setupPeriod();
        long midnight=END.plusDays(1).toEpochDay()*86400;
        for (int i=0;i<3;i++) {
            long id=file(root,"ended-"+i);
            long lastWrite=i==0?midnight-100000:midnight-1;
            jdbc.update("""
                    UPDATE tb_file_object SET status='DELETED',created_at=FROM_UNIXTIME(?),updated_at=FROM_UNIXTIME(?),
                      meter_available_at=FROM_UNIXTIME(?),meter_ended_at=NULL WHERE id=?
                    """,midnight-200000,lastWrite,i==2?midnight-100L:null,id);
        }
        var result=usage.aggregateDaily(project,END);
        assertThat(result.items().stream().filter(u->u.getUsageType()==BillingItem.STORAGE_GB_DAY).findFirst().orElseThrow().getRawQuantity()).isZero();
        assertThat(usage.aggregateDaily(project,END.plusDays(1)).items().stream().filter(u->u.getUsageType()==BillingItem.STORAGE_GB_DAY)
                .findFirst().orElseThrow().getRawQuantity()).isZero();
    }

    @Test void unrepresentableDailyLineRollsBackSnapshotsUntilRateIsCorrected() throws Exception {
        setupPeriod();
        long file=file(root,"big");
        jdbc.update("UPDATE tb_file_object SET size_bytes=2000000000,meter_available_at=FROM_UNIXTIME(?) WHERE id=?",END.toEpochDay()*86400,file);
        jdbc.update("UPDATE tb_billing_price_rule SET unit_price=600000000000 WHERE region=? AND item='STORAGE_GB_DAY'","review-"+project);
        assertThatThrownBy(()->usage.aggregateDaily(project,END)).isInstanceOf(StorageFailure.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_usage_daily WHERE project_id=?",Long.class,project)).isZero();
        long rate=jdbc.queryForObject("SELECT id FROM tb_billing_price_rule WHERE region=? AND item='STORAGE_GB_DAY'",Long.class,"review-"+project);
        call("PUT","price-rules/"+rate,Map.of("region","review-"+project,"item","STORAGE_GB_DAY","currency","USD",
                "effectiveFrom",END.toString(),"unitSize","1","unitPrice","1")).andExpect(status().isOk());
        assertThat(billing.calculateDaily(project,END).totalAmount()).isEqualTo("2.00000000");
    }
    @Test void totalOfRepresentableLinesMustAlsoFitBeforeSnapshot() {
        setupPeriod();
        long file=file(root,"sum");
        jdbc.update("UPDATE tb_file_object SET size_bytes=1000000000,meter_available_at=FROM_UNIXTIME(?) WHERE id=?",END.toEpochDay()*86400,file);
        jdbc.update("UPDATE tb_billing_price_rule SET unit_price=600000000000 WHERE region=? AND item IN ('STORAGE_GB_DAY','DOWNLOAD_REQUEST')","review-"+project);
        jdbc.update("""
                INSERT INTO tb_download_record(request_id,token_id,merchant_no,project_id,file_id,size_bytes,status,redirect_time,
                    request_date,created_by,updated_by) VALUES (UUID(),SHA2('token',256),?,?,?,0,'REDIRECTED',FROM_UNIXTIME(?),?,'seed','seed')
                """,merchant,project,file,END.toEpochDay()*86400,END);
        assertThatThrownBy(()->usage.aggregateDaily(project,END)).isInstanceOf(StorageFailure.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_usage_daily WHERE project_id=?",Long.class,project)).isZero();
    }

    @Test void secondDayThatWouldOverflowTheMonthRemainsRepairable() throws Exception {
        setupPeriod();
        var first=END.minusDays(1);
        jdbc.update("UPDATE tb_storage_project SET meter_first_day=? WHERE id=?",first,project);
        long file=file(root,"month-limit");
        jdbc.update("UPDATE tb_file_object SET size_bytes=1000000000,meter_available_at=FROM_UNIXTIME(?) WHERE id=?",first.toEpochDay()*86400,file);
        jdbc.update("UPDATE tb_billing_price_rule SET unit_price=600000000000,effective_to=? WHERE region=? AND item='STORAGE_GB_DAY'",END,"review-"+project);
        var rule=Map.of("region","review-"+project,"item","STORAGE_GB_DAY","currency","USD","effectiveFrom",END.toString(),
                "unitSize","1","unitPrice","600000000000");
        long id=data(call("POST","price-rules",rule).andExpect(status().isCreated())).get("id").asLong();
        billing.calculateDaily(project,first);
        assertThatThrownBy(()->usage.aggregateDaily(project,END)).isInstanceOf(StorageFailure.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_usage_daily WHERE project_id=? AND usage_date=?",Long.class,project,END)).isZero();
        var corrected=new HashMap<>(rule);
        corrected.put("unitPrice","1");
        call("PUT","price-rules/"+id,corrected).andExpect(status().isOk());
        billing.calculateDaily(project,END);
        assertThat(billing.calculateMonthly(project,YearMonth.from(END)).totalAmount()).isEqualTo("600000000001.00000000");
    }

    @Test void priceApiRejectsUnrepresentableUnitCharge() throws Exception {
        call("POST","price-rules",Map.of("region","review-"+project,"item","UPLOAD_REQUEST","currency","USD",
                "effectiveFrom",END.toString(),"unitSize","0.00000001","unitPrice","999999999999")).andExpect(status().isBadRequest());
    }
    @Test void missingAndForeignBillsShareErrorForEveryBillAction() throws Exception {
        long inaccessible=open();
        jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=?",user);
        for (long id:new long[]{inaccessible,Long.MAX_VALUE}) {
            for (String suffix:new String[]{"","/details","/export","/freeze","/recalculate"}) {
                boolean recalc=suffix.equals("/recalculate"),write=recalc||suffix.equals("/freeze");
                var action=call(write?"POST":"GET",recalc?"bills/recalculate":"bills/"+id+suffix,recalc?Map.of("billId",id):null);
                action.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"))
                        .andExpect(jsonPath("$.message").value("Bill not found"));
            }
        }
    }
    @Test void csvIdentifiesExactUtcPeriod() throws Exception {
        long id=open();
        var text=call("GET","bills/"+id+"/export",null).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        var lines=text.split("\\r?\\n");
        assertThat(lines).hasSize(2);
        String[] fields=lines[0].split(","),values=lines[1].split(",");
        Map<String,String> row=new HashMap<>();
        for(int i=0;i<fields.length;i++) row.put(fields[i],values[i]);
        assertThat(row).containsEntry("period_type","DAY").containsEntry("period_start",END.toString())
                .containsEntry("period_end",END.plusDays(1).toString()).containsEntry("estimate","true").containsEntry("disclaimer",BillViews.DISCLAIMER);
    }
    @Test void optionalDatePropertiesAreAbsentOnTheWire() throws Exception {
        long id=open();
        var bill=data(call("GET","bills/"+id,null).andExpect(status().isOk()));
        assertThat(bill.has("calculatedAt")).isFalse();
        var price=data(call("POST","price-rules",Map.of("region","review-"+project,"item","UPLOAD_REQUEST","currency","USD",
                "effectiveFrom",END.toString(),"unitSize","1","unitPrice","0")).andExpect(status().isCreated()));
        assertThat(price.has("effectiveTo")).isFalse();
    }
}
