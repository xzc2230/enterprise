package com.ruoyi.aws.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.aws.domain.AwsValues.*;
import com.ruoyi.aws.domain.ProjectBill;
import com.ruoyi.aws.mapper.ProjectBillMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.aws.service.AwsUsageService.WORKER;

@Service
public class AwsBillingService {
    private final JdbcTemplate db;
    private final ProjectBillMapper bills;
    private final AwsUsageService usage;
    private final BillViews views;
    private final ObjectMapper json;
    public AwsBillingService(JdbcTemplate db,ProjectBillMapper bills,AwsUsageService usage,BillViews views,ObjectMapper json) {
        this.db=db; this.bills=bills; this.usage=usage; this.views=views; this.json=json;
    }

    private static final BigDecimal MAX_AMOUNT = new BigDecimal("999999999999.99999999");

    static BigDecimal checkedAmount(BigDecimal amount) {
        if (amount.abs().compareTo(MAX_AMOUNT)>0) throw StorageFailure.billingConflict();
        return amount;
    }
    static int scale(String currency) {
        try {
            int digits=Currency.getInstance(currency).getDefaultFractionDigits();
            if (digits>=0 && digits<=8) return digits;
        } catch (IllegalArgumentException ignored) { }
        throw StorageFailure.billingConflict();
    }
    static BigDecimal amount(BillingItem item,long raw,BigDecimal size,BigDecimal price,String currency) {
        return checkedAmount(AwsUsageService.quantity(item,raw).multiply(price).divide(size,scale(currency),RoundingMode.HALF_UP));
    }

    private record Charge(String currency,BillingItem item,long raw,String unit,BigDecimal size,BigDecimal price,BigDecimal amount,long rule) {}

    @Transactional
    public BillViews.Bill calculateDaily(long project,LocalDate date) {
        return calculate(project,PeriodType.DAY,date,WORKER,false);
    }
    @Transactional
    public BillViews.Bill calculateMonthly(long project,YearMonth month) {
        return calculate(project,PeriodType.MONTH,month.atDay(1),WORKER,false);
    }
    private BillViews.Bill calculate(long project,PeriodType type,LocalDate start,String actor,boolean refresh) {
        usage.lockProject(project);
        var end=type==PeriodType.DAY?start.plusDays(1):start.plusMonths(1);
        var ids=db.queryForList("""
                SELECT id FROM tb_project_bill WHERE project_id=? AND period_type=? AND period_start=? AND period_end=? FOR UPDATE
                """,Long.class,project,type.name(),start,end);
        ProjectBill bill=ids.isEmpty()?null:bills.selectByIdForUpdate(ids.getFirst());
        if (bill!=null && bill.getStatus()!=BillStatus.OPEN && !refresh) return views.load(bill.getId());
        if (bill!=null && bill.getStatus()==BillStatus.FROZEN) throw StorageFailure.billingConflict();
        List<Charge> charges=type==PeriodType.DAY?day(project,start):month(project,start,end);
        String currency=charges.getFirst().currency();
        if (charges.stream().anyMatch(c->!currency.equals(c.currency()))) throw StorageFailure.billingConflict();
        if (bill==null) {
            bill=new ProjectBill();
            bill.setProjectId(project); bill.setCurrency(currency); bill.setPeriodType(type);
            bill.setPeriodStart(start); bill.setPeriodEnd(end); bill.setStatus(BillStatus.OPEN);
            bill.setTotalAmount(BigDecimal.ZERO); bill.setCreatedBy(actor);
            bills.insert(bill);
        } else if (!bill.getCurrency().equals(currency)) throw StorageFailure.billingConflict();

        db.update("DELETE FROM tb_project_bill_detail WHERE bill_id=? AND entry_kind='BASE'",bill.getId());
        BigDecimal total=BigDecimal.ZERO;
        for (var c:charges) {
            db.update("""
                    INSERT INTO tb_project_bill_detail(bill_id,currency,item,raw_quantity,unit,unit_size,unit_price,amount,
                        price_rule_id,entry_kind,created_by,updated_by) VALUES(?,?,?,?,?,?,?,?,?,'BASE',?,?)
                    """,bill.getId(),currency,c.item().name(),c.raw(),c.unit(),c.size(),c.price(),c.amount(),c.rule(),actor,actor);
            total=checkedAmount(total.add(c.amount()));
        }
        db.update("""
                UPDATE tb_project_bill SET total_amount=?,status='CALCULATED',calculated_at=CURRENT_TIMESTAMP(6),updated_by=?
                WHERE id=? AND status<>'FROZEN'
                """,total,actor,bill.getId());
        return views.load(bill.getId());
    }
    private List<Charge> day(long project,LocalDate date) {
        return usage.aggregateDaily(project,date).items().stream().map(u->new Charge(u.getCurrency(),u.getUsageType(),
                u.getRawQuantity(),u.getUnit(),u.getUnitSizeSnapshot(),u.getUnitPriceSnapshot(),
                amount(u.getUsageType(),u.getRawQuantity(),u.getUnitSizeSnapshot(),u.getUnitPriceSnapshot(),u.getCurrency()),
                u.getPriceRuleId())).toList();
    }
    private List<Charge> month(long project,LocalDate start,LocalDate end) {
        var first=db.queryForObject("""
                SELECT GREATEST(CAST(? AS DATE),meter_first_day,
                    DATE_ADD('1970-01-01',INTERVAL FLOOR(UNIX_TIMESTAMP(created_at)/86400) DAY))
                FROM tb_storage_project WHERE id=?
                """,LocalDate.class,start,project);
        long count=db.queryForObject("""
                SELECT COUNT(*) FROM tb_project_bill WHERE project_id=? AND period_type='DAY' AND period_start>=?
                AND period_end<=? AND status IN ('CALCULATED','FROZEN') AND ?<=UTC_DATE()
                """,Long.class,project,first,end,end);
        if (count==0 || count!=ChronoUnit.DAYS.between(first,end)) throw StorageFailure.billingConflict();
        var charges=db.query("""
                SELECT d.currency,d.item,SUM(d.raw_quantity),d.unit,d.unit_size,d.unit_price,SUM(d.amount),d.price_rule_id
                FROM tb_project_bill b JOIN tb_project_bill_detail d ON d.bill_id=b.id AND d.entry_kind='BASE'
                WHERE b.project_id=? AND b.period_type='DAY' AND b.period_start>=? AND b.period_end<=?
                    AND b.status IN ('CALCULATED','FROZEN')
                GROUP BY d.currency,d.item,d.unit,d.unit_size,d.unit_price,d.price_rule_id
                ORDER BY d.item,d.price_rule_id
                """,(r,n)->new Charge(r.getString(1),BillingItem.valueOf(r.getString(2)),r.getBigDecimal(3).longValueExact(),
                r.getString(4),r.getBigDecimal(5),r.getBigDecimal(6),r.getBigDecimal(7),r.getLong(8)),project,first,end);
        if (charges.stream().map(Charge::item).distinct().count()!=4) throw StorageFailure.billingConflict();
        return charges;
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public BillViews.Bill recalculate(long id,String operator) {
        return recalculate(id,operator,UUID.randomUUID().toString());
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public BillViews.Bill recalculate(long id,String operator,String key) {
        if (key==null || key.isBlank() || key.length()>128) throw StorageFailure.invalid();
        views.lockOwned(id);
        var before=views.load(id);
        var hash=MetadataAccess.hash(key);
        var receipt=db.queryForList("""
                SELECT receipt FROM tb_aws_bill_audit WHERE project_id=? AND operator_id=? AND operation='RECALCULATE' AND request_hash=?
                """,String.class,before.projectId(),operator,hash);
        if (!receipt.isEmpty()) {
            try {
                var previous=json.readValue(receipt.getFirst(),BillViews.Bill.class);
                if (previous.id()!=id) throw StorageFailure.billingConflict();
                return previous;
            } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
        }
        var old=views.lines(id);
        var after=calculate(before.projectId(),before.periodType(),before.periodStart(),operator,true);
        audit("RECALCULATE",before,after,old,operator,hash);
        return after;
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public BillViews.Bill freeze(long id,String operator) {
        views.lockOwned(id);
        var before=views.load(id);
        if (before.status()==BillStatus.FROZEN) return before;
        if (before.periodType()!=PeriodType.MONTH || before.status()!=BillStatus.CALCULATED) throw StorageFailure.billingConflict();
        db.update("UPDATE tb_project_bill SET status='FROZEN',frozen_at=CURRENT_TIMESTAMP(6),updated_by=? WHERE id=?",operator,id);
        var after=views.load(id);
        audit("FREEZE",before,after,views.lines(id),operator,null);
        return after;
    }
    private void audit(String operation,BillViews.Bill before,BillViews.Bill after,List<BillViews.Line> lines,String actor,String hash) {
        try {
            db.update("""
                    INSERT INTO tb_aws_bill_audit(project_id,bill_id,operator_id,operation,request_hash,previous_amount,receipt,previous_details)
                    VALUES (?,?,?,?,?,?,?,?)
                    """,before.projectId(),before.id(),actor,operation,hash,before.totalAmount(),json.writeValueAsString(after),
                    json.writeValueAsString(lines));
        } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
    }
}
