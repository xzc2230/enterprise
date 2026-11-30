package com.ruoyi.aws.domain;

import com.ruoyi.aws.domain.AwsValues.BillingItem;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public class UsageDaily extends AuditedRow {
    private Long id;
    private Long projectId;
    private LocalDate usageDate;
    private BillingItem usageType;
    private Long rawQuantity;
    private BigDecimal quantity;
    private String unit;
    private String currency;
    private Long priceRuleId;
    private BigDecimal unitSizeSnapshot;
    private BigDecimal unitPriceSnapshot;
    private Instant snapshotTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getProjectId() {
        return projectId;
    }

    public void setProjectId(Long projectId) {
        this.projectId = projectId;
    }

    public LocalDate getUsageDate() {
        return usageDate;
    }

    public void setUsageDate(LocalDate usageDate) {
        this.usageDate = usageDate;
    }

    public BillingItem getUsageType() {
        return usageType;
    }

    public void setUsageType(BillingItem usageType) {
        this.usageType = usageType;
    }

    public Long getRawQuantity() {
        return rawQuantity;
    }

    public void setRawQuantity(Long rawQuantity) {
        this.rawQuantity = rawQuantity;
    }

    public BigDecimal getQuantity() {
        return quantity;
    }

    public void setQuantity(BigDecimal quantity) {
        this.quantity = quantity;
    }

    public String getUnit() {
        return unit;
    }

    public void setUnit(String unit) {
        this.unit = unit;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public Long getPriceRuleId() {
        return priceRuleId;
    }

    public void setPriceRuleId(Long priceRuleId) {
        this.priceRuleId = priceRuleId;
    }

    public BigDecimal getUnitSizeSnapshot() {
        return unitSizeSnapshot;
    }

    public void setUnitSizeSnapshot(BigDecimal unitSizeSnapshot) {
        this.unitSizeSnapshot = unitSizeSnapshot;
    }

    public BigDecimal getUnitPriceSnapshot() {
        return unitPriceSnapshot;
    }

    public void setUnitPriceSnapshot(BigDecimal unitPriceSnapshot) {
        this.unitPriceSnapshot = unitPriceSnapshot;
    }

    public Instant getSnapshotTime() {
        return snapshotTime;
    }

    public void setSnapshotTime(Instant snapshotTime) {
        this.snapshotTime = snapshotTime;
    }
}
