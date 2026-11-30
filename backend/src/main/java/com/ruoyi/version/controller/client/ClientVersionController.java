package com.ruoyi.version.controller.client;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.StringUtils;
import com.ruoyi.version.domain.vo.ClientApiResult;
import com.ruoyi.version.domain.vo.ClientVersionResponse;
import com.ruoyi.version.service.IVersionConfigService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Cocos 客户端版本检查接口
 */
@RestController
@RequestMapping("/api/v1")
public class ClientVersionController {

    private final IVersionConfigService configService;

    public ClientVersionController(IVersionConfigService configService) {
        this.configService = configService;
    }

    @GetMapping("/version")
    public ClientApiResult<ClientVersionResponse> version(
            @RequestHeader(value = "X-Merchant-No", required = false) String merchantNoHeader,
            @RequestParam(value = "merchantNo", required = false) String merchantNoQuery,
            @RequestParam String platform,
            @RequestParam String channel) {
        String merchantNo = StringUtils.isNotEmpty(merchantNoHeader) ? merchantNoHeader : merchantNoQuery;
        if (StringUtils.isEmpty(merchantNo)) {
            return ClientApiResult.fail(40000, "merchantNo required");
        }
        try {
            ClientVersionResponse data = configService.getClientVersion(merchantNo, platform, channel);
            return ClientApiResult.success(data);
        } catch (ServiceException ex) {
            if (Integer.valueOf(40401).equals(ex.getCode()) || "商户不可用".equals(ex.getMessage())) {
                return ClientApiResult.fail(40401, ex.getMessage());
            }
            return ClientApiResult.fail(40000, ex.getMessage());
        }
    }
}
