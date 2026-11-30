package com.ruoyi.aws.domain;

import com.ruoyi.aws.domain.AwsValues.BillingItem;
import com.ruoyi.aws.domain.AwsValues.EntryKind;
import java.math.BigDecimal;

public class ProjectBillDetail extends AuditedRow {
    private Long id;
    private Long billId;
    private String currency;
    private BillingItem item;
    private Long rawQuantity;
    private String unit;
    private BigDecimal unitSize;
    private BigDecimal unitPrice;
    private BigDecimal amount;
    private Long priceRuleId;
    private EntryKind entryKind;
    private String adjustmentKey;
    private Integer lineNo;
    private Long sourceDetailId;
    private String adjustmentReason;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getBillId() {
        return billId;
    }

    public void setBillId(Long billId) {
        this.billId = billId;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public BillingItem getItem() {
        return item;
    }

    public void setItem(BillingItem item) {
        this.item = item;
    }

    public Long getRawQuantity() {
        return rawQuantity;
    }

    public void setRawQuantity(Long rawQuantity) {
        this.rawQuantity = rawQuantity;
    }

    public String getUnit() {
        return unit;
    }

    public void setUnit(String unit) {
        this.unit = unit;
    }

    public BigDecimal getUnitSize() {
        return unitSize;
    }

    public void setUnitSize(BigDecimal unitSize) {
        this.unitSize = unitSize;
    }

    public BigDecimal getUnitPrice() {
        return unitPrice;
    }

    public void setUnitPrice(BigDecimal unitPrice) {
        this.unitPrice = unitPrice;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public Long getPriceRuleId() {
        return priceRuleId;
    }

    public void setPriceRuleId(Long priceRuleId) {
        this.priceRuleId = priceRuleId;
    }

    public EntryKind getEntryKind() {
        return entryKind;
    }

    public void setEntryKind(EntryKind entryKind) {
        this.entryKind = entryKind;
    }

    public String getAdjustmentKey() {
        return adjustmentKey;
    }

    public void setAdjustmentKey(String adjustmentKey) {
        this.adjustmentKey = adjustmentKey;
    }

    public Integer getLineNo() {
        return lineNo;
    }

    public void setLineNo(Integer lineNo) {
        this.lineNo = lineNo;
    }

    public Long getSourceDetailId() {
        return sourceDetailId;
    }

    public void setSourceDetailId(Long sourceDetailId) {
        this.sourceDetailId = sourceDetailId;
    }

    public String getAdjustmentReason() {
        return adjustmentReason;
    }

    public void setAdjustmentReason(String adjustmentReason) {
        this.adjustmentReason = adjustmentReason;
    }
}
