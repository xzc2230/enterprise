package com.ruoyi.aws.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import java.time.LocalDate;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProjectResponse(long id, String merchantNo, String projectCode, String projectName,
                              long storageConfigId, String currency, EnabledStatus status, long rootFolderId,
                              boolean storageBindingLocked, String pendingCurrency, LocalDate currencyEffectiveFrom) {}
