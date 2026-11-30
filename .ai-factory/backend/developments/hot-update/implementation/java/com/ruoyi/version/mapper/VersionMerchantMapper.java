package com.ruoyi.version.mapper;

import com.ruoyi.version.domain.VersionMerchant;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface VersionMerchantMapper {

    VersionMerchant selectById(Long id);

    VersionMerchant selectByMerchantNo(String merchantNo);

    List<VersionMerchant> selectList(VersionMerchant query);

    int insert(VersionMerchant entity);

    int update(VersionMerchant entity);

    int deleteByIds(Long[] ids);

    int countConfigByMerchantNo(@Param("merchantNo") String merchantNo);
}
