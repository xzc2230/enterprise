package com.ruoyi.version.controller.admin;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.version.domain.VersionMerchant;
import com.ruoyi.version.service.IVersionMerchantService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 商户版本接口配置 — 管理端
 * 网关或 context-path 前缀 /admin-api 由部署配置决定
 */
@Deprecated(since="1.3.0")
@RestController
@RequestMapping("/version/merchant")
public class VersionMerchantAdminController extends BaseController {

    private final IVersionMerchantService merchantService;

    public VersionMerchantAdminController(IVersionMerchantService merchantService) {
        this.merchantService = merchantService;
    }

    @PreAuthorize("@ss.hasPermi('version:merchant:list')")
    @GetMapping("/list")
    public TableDataInfo list(VersionMerchant query) {
        startPage();
        List<VersionMerchant> list = merchantService.selectList(query);
        return getDataTable(list);
    }

    @PreAuthorize("@ss.hasPermi('version:merchant:query')")
    @GetMapping("/{id}")
    public AjaxResult getInfo(@PathVariable Long id) {
        return success(merchantService.selectById(id));
    }

    @PreAuthorize("@ss.hasPermi('version:merchant:add')")
    @Log(title = "商户版本配置", businessType = BusinessType.INSERT)
    @PostMapping
    public AjaxResult add(@Validated @RequestBody VersionMerchant entity) {
        entity.setCreateBy(getUsername());
        entity.setUpdateBy(getUsername());
        return toAjax(merchantService.insert(entity));
    }

    @PreAuthorize("@ss.hasPermi('version:merchant:edit')")
    @Log(title = "商户版本配置", businessType = BusinessType.UPDATE)
    @PutMapping
    public AjaxResult edit(@Validated @RequestBody VersionMerchant entity) {
        entity.setUpdateBy(getUsername());
        return toAjax(merchantService.update(entity));
    }

    @PreAuthorize("@ss.hasPermi('version:merchant:remove')")
    @Log(title = "商户版本配置", businessType = BusinessType.DELETE)
    @DeleteMapping("/{ids}")
    public AjaxResult remove(@PathVariable Long[] ids) {
        return toAjax(merchantService.deleteByIds(ids));
    }
}
