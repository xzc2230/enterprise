package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.AwsValues.BillingItem;
import com.ruoyi.aws.domain.UsageDaily;
import com.ruoyi.aws.mapper.UsageDailyMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AwsUsageService {
    static final String WORKER = "service:aws-billing";
    private final JdbcTemplate db;
    private final UsageDailyMapper daily;

    public AwsUsageService(JdbcTemplate db, UsageDailyMapper daily) {
        this.db = db;
        this.daily = daily;
    }

    public record AwsUsageDaily(long projectId, LocalDate date, List<UsageDaily> items) {}
    private record Terms(String region, String currency) {}
    private record Rate(long id, BillingItem item, BigDecimal size, BigDecimal price) {}

    void lockProject(long project) {
        if (db.queryForList("SELECT id FROM tb_storage_project WHERE id=? FOR UPDATE",Long.class,project).isEmpty())
            throw StorageFailure.missingProject();
    }

    static BigDecimal quantity(BillingItem item, long raw) {
        return switch (item) {
            case STORAGE_GB_DAY, DOWNLOAD_GB -> BigDecimal.valueOf(raw,9);
            default -> BigDecimal.valueOf(raw);
        };
    }

    @Transactional
    public AwsUsageDaily aggregateDaily(long project, LocalDate date) {
        lockProject(project);
        db.queryForObject("SELECT singleton FROM tb_aws_price_write_lock WHERE singleton=1 FOR SHARE",Integer.class);
        var existing = daily.selectList(project,date);
        if (!existing.isEmpty()) {
            if (existing.size()!=BillingItem.values().length) throw StorageFailure.billingConflict();
            return new AwsUsageDaily(project,date,existing);
        }
        var terms = db.query("""
                SELECT COALESCE((SELECT JSON_UNQUOTE(JSON_EXTRACT(p.meter_prior_regions,CONCAT('$."',j.d,'"')))
                    FROM JSON_TABLE(JSON_KEYS(p.meter_prior_regions),'$[*]' COLUMNS(d DATE PATH '$')) j
                    WHERE j.d>? ORDER BY j.d LIMIT 1),c.region),
                    COALESCE((SELECT h.currency FROM tb_file_operation_task h WHERE h.project_id=p.id
                    AND h.task_type='CURRENCY_CHANGE' AND h.effective_month<=?
                    ORDER BY h.effective_month DESC LIMIT 1),p.currency)
                FROM tb_storage_project p JOIN tb_aws_storage_config c ON c.id=p.storage_config_id
                WHERE p.id=? AND p.meter_first_day<=? AND ?<UTC_DATE()
                """,(r,n)->new Terms(r.getString(1),r.getString(2)),date,date,project,date,date);
        if (terms.size()!=1) throw StorageFailure.billingConflict();
        var term = terms.getFirst();
        var rates = db.query("""
                SELECT id,item,unit_size,unit_price FROM tb_billing_price_rule
                WHERE region=? AND currency=? AND effective_from<=? AND (effective_to IS NULL OR effective_to>?)
                """,(r,n)->new Rate(r.getLong(1),BillingItem.valueOf(r.getString(2)),r.getBigDecimal(3),r.getBigDecimal(4)),
                term.region(),term.currency(),date,date);
        if (rates.size()!=4 || rates.stream().map(Rate::item).distinct().count()!=4) throw StorageFailure.billingConflict();

        var raw = new EnumMap<BillingItem,Long>(BillingItem.class);
        long start = date.toEpochDay()*86400, end = start+86400;
        // A pre-upgrade writer may have crossed a lifecycle boundary without a receipt.
        if (db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM tb_file_object f JOIN tb_storage_project p ON p.id=f.project_id
                  WHERE f.project_id=? AND f.created_at<FROM_UNIXTIME(?) AND (
                    (f.status IN ('AVAILABLE','RECYCLED') AND f.meter_available_at IS NULL) OR
                    ((f.status IN ('DELETING','DELETED') OR f.failure_kind='RECONCILIATION') AND (
                      (f.meter_available_at IS NULL AND UNIX_TIMESTAMP(f.updated_at)>=DATEDIFF(p.meter_first_day,'1970-01-01')*86400)
                      OR (f.meter_available_at<FROM_UNIXTIME(?) AND f.meter_ended_at IS NULL)))))
                """,Boolean.class,project,end,end)) throw StorageFailure.billingConflict();
        raw.put(BillingItem.STORAGE_GB_DAY,db.queryForObject("""
                SELECT COALESCE(SUM(size_bytes),0) FROM tb_file_object WHERE project_id=?
                    AND meter_available_at<FROM_UNIXTIME(?) AND (meter_ended_at IS NULL OR meter_ended_at>=FROM_UNIXTIME(?))
                """,BigDecimal.class,project,end,end).longValueExact());
        raw.put(BillingItem.UPLOAD_REQUEST,db.queryForObject("""
                SELECT COUNT(*) FROM tb_file_operation_task WHERE project_id=? AND task_type='UPLOAD_EVENT'
                AND result->>'$.outcome' IN ('SUCCEEDED','FAILED') AND occurred_at>=FROM_UNIXTIME(?)
                AND occurred_at<FROM_UNIXTIME(?)
                """,Long.class,project,start,end));
        db.query("""
                SELECT COUNT(*),COALESCE(SUM(size_bytes),0) FROM tb_download_record
                WHERE project_id=? AND request_date=? AND status='REDIRECTED'
                """,r->{raw.put(BillingItem.DOWNLOAD_REQUEST,r.getLong(1));
                        raw.put(BillingItem.DOWNLOAD_GB,r.getBigDecimal(2).longValueExact());},project,date);
        BigDecimal dayAmount = rates.stream().map(rate -> AwsBillingService.amount(rate.item(),raw.get(rate.item()),
                rate.size(),rate.price(),term.currency())).reduce(BigDecimal.ZERO,BigDecimal::add);
        AwsBillingService.checkedAmount(dayAmount);

        // A month sums individually rounded daily charges. Keep the final pending day
        // repairable even when each daily amount separately fits the column.
        LocalDate month = date.withDayOfMonth(1);
        var otherAmounts = db.query("""
                SELECT u.usage_type,u.raw_quantity,u.unit_size_snapshot,u.unit_price_snapshot,u.currency
                FROM tb_usage_daily u JOIN tb_storage_project p ON p.id=u.project_id
                WHERE u.project_id=? AND u.usage_date>=GREATEST(?,p.meter_first_day) AND u.usage_date<?
                """,(r,n)->AwsBillingService.amount(BillingItem.valueOf(r.getString(1)),r.getLong(2),r.getBigDecimal(3),
                r.getBigDecimal(4),r.getString(5)),project,month,month.plusMonths(1));
        AwsBillingService.checkedAmount(otherAmounts.stream().reduce(dayAmount,BigDecimal::add));

        for (var rate : rates) {
            var item = rate.item();
            var row = new UsageDaily();
            row.setProjectId(project);
            row.setUsageDate(date);
            row.setUsageType(item);
            row.setRawQuantity(raw.get(item));
            row.setQuantity(quantity(item,raw.get(item)));
            row.setUnit(switch(item) { case STORAGE_GB_DAY -> "GB-day"; case DOWNLOAD_GB -> "GB"; default -> "request"; });
            row.setCurrency(term.currency());
            row.setPriceRuleId(rate.id());
            row.setUnitSizeSnapshot(rate.size());
            row.setUnitPriceSnapshot(rate.price());
            row.setSnapshotTime(java.time.Instant.ofEpochSecond(end));
            row.setCreatedBy(WORKER);
            daily.insert(row);
        }
        return new AwsUsageDaily(project,date,daily.selectList(project,date));
    }
}
