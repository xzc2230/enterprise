package com.ruoyi.aws.schema;

import com.ruoyi.aws.domain.AwsValues.BillingItem;
import com.ruoyi.aws.service.AwsUsageService;
import com.ruoyi.aws.service.StorageFailure;
import java.time.LocalDate;
import java.util.Map;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

class AwsLegacyMeterCutoffTest extends AwsMigrationFixture {
    static final LocalDate DAY=LocalDate.of(2025,3,1);
    @Autowired AwsUsageService usage;
    @Autowired SqlSessionFactory sessions;
    @Autowired PlatformTransactionManager transactions;

    void rates(long config,String region,String price) {
        jdbc.update("UPDATE tb_aws_storage_config SET region=? WHERE id=?",region,config);
        for (var item:BillingItem.values()) jdbc.update("""
                INSERT INTO tb_billing_price_rule(region,item,currency,effective_from,unit_size,unit_price,created_by,updated_by)
                VALUES(?,?,'USD',?,1,?,'seed','seed')
                """,region,item.name(),DAY.minusDays(5),price);
    }

    /** Execute the previous writer's actual guarded multi-table switch without recording a metering receipt. */
    void oldSwitch(long project,long source,long target,long task) {
        var args=Map.of("id",project,"source",source,"target",target,"version",0,"taskId",task,"claimVersion",1,"actor",ACTOR);
        var stmt=sessions.getConfiguration().getMappedStatement("com.ruoyi.aws.mapper.StorageProjectMapper.completeMigration");
        var bound=stmt.getBoundSql(args);
        var sql=bound.getSql().replaceFirst("(?s)SET p\\.meter_prior_regions=.*?p\\.storage_config_id =","SET p.storage_config_id =");
        assertThat(sql).doesNotContain("p.meter_prior_regions=","p.meter_binding_receipts=");
        jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) conn->{
            try(var prepared=conn.prepareStatement(sql)) {
                stmt.getConfiguration().newParameterHandler(stmt,args,bound).setParameters(prepared);
                assertThat(prepared.executeUpdate()).isPositive();
            }
            return null;
        });
    }
    long migrate(boolean spansClose,boolean oldWriter) {
        long project=createProject("legacy-meter-"+java.util.UUID.randomUUID().toString().substring(0,8));
        long source=projects.selectById(project).getStorageConfigId(),target=createConfiguration();
        rates(source,"from-"+project,"1"); rates(target,"to-"+project,"2");
        jdbc.update("UPDATE tb_storage_project SET meter_first_day=? WHERE id=?",DAY.minusDays(5),project);
        new TransactionTemplate(transactions).executeWithoutResult(s->{
            long midnight=DAY.toEpochDay()*86400;
            try {
                jdbc.execute("SET timestamp="+(midnight+(spansClose?-600:600)));
                long task=migration(project,source,target,0).getId();
                claim(task,0,ACTOR);
                assertThat(tasks.verifyStorageMigration(task,1,ACTOR)).isOne();
                jdbc.execute("SET timestamp="+(midnight+1200));
                if (oldWriter) oldSwitch(project,source,target,task);
                else assertThat(projects.completeMigration(project,source,target,0,task,1,ACTOR)).isPositive();
                assertThat(tasks.finishStorageMigration(task,1,ACTOR)).isOne();
            } finally { jdbc.execute("SET timestamp=0"); }
        });
        if (oldWriter) assertThat(jdbc.queryForObject("SELECT JSON_LENGTH(meter_prior_regions) FROM tb_storage_project WHERE id=?",Integer.class,project)).isZero();
        return project;
    }

    @Test void previousWriterUsesSourceBeforeAndTargetAfterProvenSwitch() {
        long project=migrate(false,true);
        assertThat(usage.aggregateDaily(project,DAY.minusDays(1)).items()).allSatisfy(u->assertThat(u.getUnitPriceSnapshot()).isEqualByComparingTo("1"));
        assertThat(usage.aggregateDaily(project,DAY).items()).allSatisfy(u->assertThat(u.getUnitPriceSnapshot()).isEqualByComparingTo("2"));
    }
    @Test void crossMidnightLegacyReceiptWithNoExactInstantCannotAssignTheAmbiguousDay() {
        long project=migrate(true,true);
        assertThatThrownBy(()->usage.aggregateDaily(project,DAY.minusDays(1))).isInstanceOf(StorageFailure.class);
        assertThat(usage.aggregateDaily(project,DAY.minusDays(2)).items()).allSatisfy(u->assertThat(u.getUnitPriceSnapshot()).isEqualByComparingTo("1"));
        assertThat(usage.aggregateDaily(project,DAY).items()).allSatisfy(u->assertThat(u.getUnitPriceSnapshot()).isEqualByComparingTo("2"));
    }

    @Test void newSwitchCarriesAnExactInstantEvenIfTaskSpansMidnight() {
        long project=migrate(true,false);
        assertThat(jdbc.queryForObject("SELECT JSON_CONTAINS_PATH(meter_binding_receipts,'one','$.\"0\".micros') FROM tb_storage_project WHERE id=?",
                Boolean.class,project)).isTrue();
        jdbc.update("UPDATE tb_storage_project SET meter_prior_regions=JSON_OBJECT() WHERE id=?",project);
        assertThat(usage.aggregateDaily(project,DAY.minusDays(1)).items()).allSatisfy(u->assertThat(u.getUnitPriceSnapshot()).isEqualByComparingTo("1"));
        assertThat(usage.aggregateDaily(project,DAY).items()).allSatisfy(u->assertThat(u.getUnitPriceSnapshot()).isEqualByComparingTo("2"));
    }
    @Test void missingLegacySwitchCannotSubstituteTheCurrentRateForAHistoricalClose() {
        long project=migrate(false,true);
        jdbc.update("DELETE FROM tb_file_operation_task WHERE project_id=? AND task_type='STORAGE_MIGRATE'",project);
        assertThatThrownBy(()->usage.aggregateDaily(project,DAY.minusDays(1))).isInstanceOf(StorageFailure.class);
    }
    @Test void emptyRebindRecordsTheGenerationForHistoricalClose() {
        long project=createProject("empty-meter-"+java.util.UUID.randomUUID().toString().substring(0,8));
        long source=projects.selectById(project).getStorageConfigId(),target=createConfiguration();
        rates(source,"from-"+project,"1"); rates(target,"to-"+project,"2");
        jdbc.update("UPDATE tb_storage_project SET meter_first_day=? WHERE id=?",DAY.minusDays(5),project);
        assertThat(projects.rebindEmpty(project,source,target,0,configVersion(target),ACTOR)).isOne();
        jdbc.update("UPDATE tb_storage_project SET meter_prior_regions=JSON_OBJECT() WHERE id=?",project);
        assertThat(usage.aggregateDaily(project,DAY).items()).allSatisfy(u->assertThat(u.getUnitPriceSnapshot()).isEqualByComparingTo("1"));
    }

    @Test void completeV140CalendarResolvesALegacySwitchSpanningMidnight() {
        long project=migrate(true,true);
        jdbc.update("UPDATE tb_storage_project SET meter_prior_regions=JSON_OBJECT(?,?) WHERE id=?",DAY.toString(),"from-"+project,project);
        assertThat(usage.aggregateDaily(project,DAY.minusDays(1)).items()).allSatisfy(u->assertThat(u.getUnitPriceSnapshot()).isEqualByComparingTo("1"));
        assertThat(usage.aggregateDaily(project,DAY).items()).allSatisfy(u->assertThat(u.getUnitPriceSnapshot()).isEqualByComparingTo("2"));
    }
}
