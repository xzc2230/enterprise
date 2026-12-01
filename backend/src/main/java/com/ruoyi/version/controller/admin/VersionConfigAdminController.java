package com.ruoyi.version.controller.admin;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.version.domain.VersionConfig;
import com.ruoyi.version.service.IVersionConfigService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Deprecated(since="1.3.0")
@RestController
@RequestMapping("/version/config")
public class VersionConfigAdminController extends BaseController {

    private final IVersionConfigService configService;

    public VersionConfigAdminController(IVersionConfigService configService) {
        this.configService = configService;
    }

    @PreAuthorize("@ss.hasPermi('version:config:list')")
    @GetMapping("/list")
    public TableDataInfo list(VersionConfig query) {
        startPage();
        List<VersionConfig> list = configService.selectList(query);
        return getDataTable(list);
    }

    @PreAuthorize("@ss.hasPermi('version:config:query')")
    @GetMapping("/{id}")
    public AjaxResult getInfo(@PathVariable Long id) {
        return success(configService.selectById(id));
    }

    @PreAuthorize("@ss.hasPermi('version:config:add')")
    @Log(title = "版本配置", businessType = BusinessType.INSERT)
    @PostMapping
    public AjaxResult add(@Validated @RequestBody VersionConfig entity) {
        entity.setCreateBy(getUsername());
        entity.setUpdateBy(getUsername());
        return toAjax(configService.insert(entity));
    }

    @PreAuthorize("@ss.hasPermi('version:config:edit')")
    @Log(title = "版本配置", businessType = BusinessType.UPDATE)
    @PutMapping
    public AjaxResult edit(@Validated @RequestBody VersionConfig entity) {
        entity.setUpdateBy(getUsername());
        return toAjax(configService.update(entity));
    }

    @PreAuthorize("@ss.hasPermi('version:config:publish')")
    @Log(title = "版本配置", businessType = BusinessType.UPDATE)
    @PutMapping("/{id}/publish")
    public AjaxResult publish(@PathVariable Long id) {
        return toAjax(configService.publish(id, getUsername()));
    }

    @PreAuthorize("@ss.hasPermi('version:config:add')")
    @Log(title = "版本配置", businessType = BusinessType.INSERT)
    @PostMapping("/{id}/copy")
    public AjaxResult copy(@PathVariable Long id) {
        Long newId = configService.copy(id);
        return success(newId);
    }

    @PreAuthorize("@ss.hasPermi('version:config:remove')")
    @Log(title = "版本配置", businessType = BusinessType.DELETE)
    @DeleteMapping("/{ids}")
    public AjaxResult remove(@PathVariable Long[] ids) {
        return toAjax(configService.deleteByIds(ids));
    }
}
