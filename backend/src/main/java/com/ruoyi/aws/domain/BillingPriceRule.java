package com.ruoyi.aws.domain;

import com.ruoyi.aws.domain.AwsValues.BillingItem;
import java.math.BigDecimal;
import java.time.LocalDate;

public class BillingPriceRule extends AuditedRow {
    private Long id;
    private String region;
    private BillingItem item;
    private String currency;
    private LocalDate effectiveFrom;
    private LocalDate effectiveTo;
    private BigDecimal unitSize;
    private BigDecimal unitPrice;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getRegion() {
        return region;
    }

    public void setRegion(String region) {
        this.region = region;
    }

    public BillingItem getItem() {
        return item;
    }

    public void setItem(BillingItem item) {
        this.item = item;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public LocalDate getEffectiveFrom() {
        return effectiveFrom;
    }

    public void setEffectiveFrom(LocalDate effectiveFrom) {
        this.effectiveFrom = effectiveFrom;
    }

    public LocalDate getEffectiveTo() {
        return effectiveTo;
    }

    public void setEffectiveTo(LocalDate effectiveTo) {
        this.effectiveTo = effectiveTo;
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
}
