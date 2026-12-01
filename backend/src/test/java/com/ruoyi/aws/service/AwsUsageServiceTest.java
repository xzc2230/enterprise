package com.ruoyi.aws.service;

import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.*;

class AwsUsageServiceTest extends MetadataHttpFixture {
    @Autowired AwsUsageService usage;
    static final LocalDate DAY = LocalDate.of(2025, 2, 28);

    @Test void snapshotUsesEndOfUtcDayAndOnlyObservedEvents() throws Exception {
        String region = "usage-" + project;
        jdbc.update("UPDATE tb_storage_project SET meter_first_day=? WHERE id=?",DAY,project);
        jdbc.update("UPDATE tb_aws_storage_config SET region=? WHERE id=?",region,config);
        jdbc.update("UPDATE tb_file_operation_task SET effective_month=? WHERE project_id=? AND task_type='CURRENCY_CHANGE'",DAY.withDayOfMonth(1),project);
        for (var item : com.ruoyi.aws.domain.AwsValues.BillingItem.values())
            jdbc.update("""
                INSERT INTO tb_billing_price_rule(region,item,currency,effective_from,unit_size,unit_price,created_by,updated_by)
                VALUES (?,?,'USD',?,1,.25,'seed','seed')
                """,region,item.name(),DAY);
        long one = file(root,"first");
        long two = file(root,"recycled");
        call("DELETE","files/"+two,null).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNoContent());
        jdbc.update("UPDATE tb_file_object SET meter_available_at=FROM_UNIXTIME(?) WHERE project_id=?",DAY.toEpochDay()*86400,project);
        file(root,"tomorrow");
        for (var outcome : new String[]{"SUCCEEDED","FAILED",null}) {
            String key = UUID.randomUUID().toString();
            jdbc.update("""
                INSERT INTO tb_file_operation_task(merchant_no,project_id,task_type,operation,subject_id,key_hash,payload_hash,
                    payload,status,upload_session_hash,part_number,attempt_id,result,occurred_at,created_by,updated_by)
                VALUES (?,?,'UPLOAD_EVENT','UPLOAD_EVENT','service:test',SHA2(?,256),SHA2(?,256),JSON_OBJECT(),'SUCCEEDED',
                    SHA2('s',256),1,?,IF(? IS NULL,NULL,JSON_OBJECT('outcome',?)),FROM_UNIXTIME(?),'seed','seed')
                """,merchant,project,key,key,key,outcome,outcome,DAY.plusDays(1).toEpochDay()*86400-1);
        }
        for (var day : new LocalDate[]{DAY, DAY.plusDays(1)})
            jdbc.update("""
                INSERT INTO tb_download_record(request_id,token_id,merchant_no,project_id,file_id,size_bytes,status,redirect_time,
                    request_date,created_by,updated_by) VALUES (UUID(),SHA2('token',256),?,?,?,333,'REDIRECTED',FROM_UNIXTIME(?),?,'seed','seed')
                """,merchant,project,one,day.toEpochDay()*86400,day);
        usage.aggregateDaily(project,DAY);
        usage.aggregateDaily(project,DAY);
        assertThat(jdbc.queryForList("SELECT raw_quantity FROM tb_usage_daily WHERE project_id=? ORDER BY usage_type",Long.class,project))
                .containsExactly(20L,2L,1L,333L);
        assertThatThrownBy(() -> usage.aggregateDaily(project,DAY.minusDays(1))).isInstanceOf(StorageFailure.class);
    }
}
