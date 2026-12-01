package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.AwsValues.*;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import com.ruoyi.auth.security.LoginUser;

/** Shared read model for administrative JSON, CSV and the recalculation receipt. */
@Component
public class BillViews {
    public static final String DISCLAIMER = "平台估算账单，不等同于 AWS 官方结算单";
    public record Bill(long id,long projectId,PeriodType periodType,LocalDate periodStart,LocalDate periodEnd,
                       String currency,BillStatus status,String totalAmount,String storageAmount,String requestAmount,
                       String transferAmount,Instant calculatedAt,boolean estimate,String disclaimer) {}
    public record Line(BillingItem item,String rawQuantity,String unit,String unitSize,String unitPrice,String amount,long priceRuleId) {}
    public record Details(long billId,String currency,List<Line> items,boolean estimate,String disclaimer) {}
    public record Page(List<Bill> items,long total,boolean estimate,String disclaimer) {}

    final JdbcTemplate db;
    private final AwsProjectAccessService access;
    BillViews(JdbcTemplate db,AwsProjectAccessService access) { this.db=db; this.access=access; }

    private static final String SELECT = """
            SELECT b.*, UNIX_TIMESTAMP(b.calculated_at) AS calc_epoch,
                COALESCE((SELECT SUM(amount) FROM tb_project_bill_detail d WHERE d.bill_id=b.id AND entry_kind='BASE'
                  AND item='STORAGE_GB_DAY'),0) AS storage,
                COALESCE((SELECT SUM(amount) FROM tb_project_bill_detail d WHERE d.bill_id=b.id AND entry_kind='BASE'
                  AND item IN ('UPLOAD_REQUEST','DOWNLOAD_REQUEST')),0) AS requests,
                COALESCE((SELECT SUM(amount) FROM tb_project_bill_detail d WHERE d.bill_id=b.id AND entry_kind='BASE'
                  AND item='DOWNLOAD_GB'),0) AS transfer
            FROM tb_project_bill b
            """;
    private Bill row(ResultSet r,int n) throws SQLException {
        var stamp=r.getBigDecimal("calc_epoch");
        return new Bill(r.getLong("id"),r.getLong("project_id"),PeriodType.valueOf(r.getString("period_type")),
                r.getObject("period_start",LocalDate.class),r.getObject("period_end",LocalDate.class),r.getString("currency"),
                BillStatus.valueOf(r.getString("status")),decimal(r,"total_amount"),decimal(r,"storage"),decimal(r,"requests"),
                decimal(r,"transfer"),stamp==null?null:Instant.ofEpochSecond(stamp.longValue(),stamp.remainder(BigDecimal.ONE)
                .movePointRight(9).longValue()),true,DISCLAIMER);
    }
    static String decimal(ResultSet r,String column) throws SQLException { return r.getBigDecimal(column).toPlainString(); }
    Bill load(long id) {
        return db.query(SELECT+" WHERE b.id=?",this::row,id).stream().findFirst().orElseThrow(StorageFailure::metadataMissing);
    }
    @Transactional(readOnly=true)
    public Bill get(long id) {
        Bill bill=load(id);
        access.requireReadable(bill.projectId(),LoginUser.required());
        return bill;
    }
    void lockOwned(long id) {
        // A locking read obtains the current grant and project before establishing a snapshot.
        var projects=db.queryForList("SELECT project_id FROM tb_project_bill WHERE id=?",Long.class,id);
        if (projects.isEmpty()) throw StorageFailure.metadataMissing();
        access.requireScoped(projects.getFirst(),LoginUser.required(),true);
    }
    @Transactional(readOnly=true)
    public Details details(long id) {
        var bill=get(id);
        return new Details(id,bill.currency(),lines(id),true,DISCLAIMER);
    }
    List<Line> lines(long id) {
        return db.query("""
                SELECT * FROM tb_project_bill_detail WHERE bill_id=? AND entry_kind='BASE' ORDER BY item,price_rule_id
                """,(r,n)->new Line(BillingItem.valueOf(r.getString("item")),r.getString("raw_quantity"),r.getString("unit"),
                decimal(r,"unit_size"),decimal(r,"unit_price"),decimal(r,"amount"),r.getLong("price_rule_id")),id);
    }
    @Transactional(readOnly=true)
    public Page list(String merchant,Long project,PeriodType type,LocalDate start,LocalDate end,BillStatus status,int page,int pageSize) {
        if (page<1 || pageSize<1 || pageSize>200 || (start!=null && end!=null && end.isBefore(start))) throw StorageFailure.invalid();
        long user=LoginUser.required().userId();
        if (project!=null) access.requireReadable(project,LoginUser.required());
        StringBuilder where=new StringBuilder("""
                 JOIN tb_storage_project p ON p.id=b.project_id WHERE (
                 EXISTS(SELECT 1 FROM sys_user_project_scope s WHERE s.user_id=? AND s.project_id=p.id)
                 OR EXISTS(SELECT 1 FROM sys_user_merchant_scope s WHERE s.user_id=? AND s.merchant_no=p.merchant_no))
                """);
        var args=new ArrayList<Object>(List.of(user,user));
        filter(where,args,"p.merchant_no=?",merchant);
        filter(where,args,"p.id=?",project);
        filter(where,args,"b.period_type=?",type==null?null:type.name());
        filter(where,args,"b.period_start>=?",start);
        filter(where,args,"b.period_end<=?",end);
        filter(where,args,"b.status=?",status==null?null:status.name());
        long count=db.queryForObject("SELECT COUNT(*) FROM tb_project_bill b"+where,Long.class,args.toArray());
        args.add(pageSize); args.add((long)(page-1)*pageSize);
        return new Page(db.query(SELECT+where+" ORDER BY b.period_start DESC,b.id DESC LIMIT ? OFFSET ?",this::row,args.toArray()),
                count,true,DISCLAIMER);
    }
    static void filter(StringBuilder where,List<Object> args,String clause,Object value) {
        if (value!=null) { where.append(" AND ").append(clause); args.add(value); }
    }
}
