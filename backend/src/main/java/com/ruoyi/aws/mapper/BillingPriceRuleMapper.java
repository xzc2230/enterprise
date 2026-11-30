package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.AwsValues.BillingItem;
import com.ruoyi.aws.domain.BillingPriceRule;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface BillingPriceRuleMapper {
    BillingPriceRule selectById(@Param("id") long id);

    List<BillingPriceRule> selectList(@Param("region") String region, @Param("currency") String currency);

    int insert(BillingPriceRule row);

    int update(BillingPriceRule row);

    List<BillingPriceRule> lockPriceDimension(
            @Param("region") String region,
            @Param("item") BillingItem item,
            @Param("currency") String currency);
}
