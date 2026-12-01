package com.ruoyi.aws.service;

import com.fasterxml.jackson.annotation.JsonInclude;

import com.ruoyi.aws.domain.AwsValues.BillingItem;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AwsPriceService {
    public record Write(String region,BillingItem item,String currency,LocalDate effectiveFrom,LocalDate effectiveTo,
                        String unitSize,String unitPrice) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Price(long id,String region,BillingItem item,String currency,LocalDate effectiveFrom,LocalDate effectiveTo,
                        String unitSize,String unitPrice) {}
    public record Page(List<Price> items,long total) {}
    private final JdbcTemplate db;
    public AwsPriceService(JdbcTemplate db) { this.db=db; }

    private Price read(ResultSet r,int n) throws SQLException {
        return new Price(r.getLong("id"),r.getString("region"),BillingItem.valueOf(r.getString("item")),r.getString("currency"),
                r.getObject("effective_from",LocalDate.class),r.getObject("effective_to",LocalDate.class),
                BillViews.decimal(r,"unit_size"),BillViews.decimal(r,"unit_price"));
    }
    @Transactional(readOnly=true)
    public Page list(String region,String currency,int page,int pageSize) {
        if (page<1 || pageSize<1 || pageSize>200) throw StorageFailure.invalid();
        StringBuilder where=new StringBuilder(" FROM tb_billing_price_rule WHERE 1=1");
        var args=new ArrayList<>();
        BillViews.filter(where,args,"region=?",region);
        BillViews.filter(where,args,"currency=?",currency);
        long total=db.queryForObject("SELECT COUNT(*)"+where,Long.class,args.toArray());
        args.add(pageSize); args.add((long)(page-1)*pageSize);
        return new Page(db.query("SELECT *"+where+" ORDER BY region,item,currency,effective_from,id LIMIT ? OFFSET ?",
                this::read,args.toArray()),total);
    }
    @Transactional
    public Price write(Long id,Write w,String actor) {
        if (w==null || w.region()==null || w.region().isBlank() || w.region().length()>64 || !w.region().equals(w.region().strip())
                || w.item()==null || w.currency()==null || !w.currency().matches("[A-Z]{3}") || w.effectiveFrom()==null
                || w.effectiveTo()!=null && !w.effectiveFrom().isBefore(w.effectiveTo())) throw StorageFailure.invalid();
        try { AwsBillingService.scale(w.currency()); } catch (StorageFailure e) {throw StorageFailure.invalid();}
        var size=decimal(w.unitSize()); var price=decimal(w.unitPrice());
        if (size.signum()==0) throw StorageFailure.invalid();
        // The rounded price of one request or one GB must fit a bill line.
        long rawUnit=switch(w.item()) {
            case STORAGE_GB_DAY,DOWNLOAD_GB -> 1_000_000_000L;
            default -> 1L;
        };
        try { AwsBillingService.amount(w.item(),rawUnit,size,price,w.currency()); }
        catch (StorageFailure unrepresentable) { throw StorageFailure.invalid(); }
        // Edits may move a rule across dimensions. This lock also covers the empty-range insert case.
        db.queryForObject("SELECT singleton FROM tb_aws_price_write_lock WHERE singleton=1 FOR UPDATE",Integer.class);
        if (id!=null) {
            var old=db.query("SELECT * FROM tb_billing_price_rule WHERE id=?",this::read,id)
                    .stream().findFirst().orElseThrow(StorageFailure::metadataMissing);
            if ((!old.currency().equals(w.currency()) || !old.region().equals(w.region()) || old.item()!=w.item()
                    || size.compareTo(new BigDecimal(old.unitSize()))!=0 || price.compareTo(new BigDecimal(old.unitPrice()))!=0)
                    && db.queryForObject("SELECT EXISTS(SELECT 1 FROM tb_usage_daily WHERE price_rule_id=?)",
                        Boolean.class,id)) throw StorageFailure.billingConflict();
        }
        if (db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM tb_billing_price_rule WHERE region=? AND item=? AND currency=?
                  AND id<>? AND (effective_to IS NULL OR effective_to>?) AND (? IS NULL OR effective_from<?))
                """,Boolean.class,w.region(),w.item().name(),w.currency(),id==null?0L:id,w.effectiveFrom(),
                w.effectiveTo(),w.effectiveTo())) throw StorageFailure.billingConflict();
        if (id==null) {
            db.update("""
                    INSERT INTO tb_billing_price_rule(region,item,currency,effective_from,effective_to,unit_size,unit_price,created_by,updated_by)
                    VALUES(?,?,?,?,?,?,?,?,?)
                    """,w.region(),w.item().name(),w.currency(),w.effectiveFrom(),w.effectiveTo(),size,price,actor,actor);
            id=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        } else {
            db.update("""
                    UPDATE tb_billing_price_rule SET region=?,item=?,currency=?,effective_from=?,effective_to=?,unit_size=?,
                      unit_price=?,updated_by=? WHERE id=?
                    """,w.region(),w.item().name(),w.currency(),w.effectiveFrom(),w.effectiveTo(),size,price,actor,id);
        }
        return db.queryForObject("SELECT * FROM tb_billing_price_rule WHERE id=?",this::read,id);
    }
    private BigDecimal decimal(String value) {
        if (value==null || !value.matches("[0-9]{1,12}(\\.[0-9]{1,8})?")) throw StorageFailure.invalid();
        return new BigDecimal(value);
    }
}
