package com.ruoyi.aws.service;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static com.ruoyi.aws.domain.AwsValues.BillingItem.*;

class AwsBillingServiceTest {
    @Test void roundsEachLineAtCurrencyPrecisionAfterExactUnitConversion() {
        assertThat(AwsBillingService.amount(STORAGE_GB_DAY,1_500_000_000L,BigDecimal.ONE,new BigDecimal("0.11"),"USD"))
                .isEqualByComparingTo("0.17");
        assertThat(AwsBillingService.amount(UPLOAD_REQUEST,5,new BigDecimal("1000"),new BigDecimal("100"),"JPY"))
                .isEqualByComparingTo("1");
        assertThat(AwsBillingService.amount(DOWNLOAD_GB,1,BigDecimal.ONE,new BigDecimal("500000"),"KWD"))
                .isEqualByComparingTo("0.001");
    }
}
