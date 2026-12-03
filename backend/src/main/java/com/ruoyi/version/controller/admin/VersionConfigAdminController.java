package com.ruoyi.version.controller.admin;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.aws.dto.LegacyVersionConfigRequest;
import com.ruoyi.aws.service.LegacyVersionConfigService;
import com.ruoyi.aws.service.StorageFailure;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/version/config")
public class VersionConfigAdminController extends BaseController {
    private final LegacyVersionConfigService configService;
    public VersionConfigAdminController(LegacyVersionConfigService configService) { this.configService=configService; }

    @PreAuthorize("@ss.hasPermi('version:config:list') or @ss.hasPermi('aws:release:list')")
    @GetMapping("/list")
    public TableDataInfo list(@RequestParam(required=false) Long projectId,@RequestParam(required=false) String merchantNo,
            @RequestParam(required=false) String platform,@RequestParam(required=false) String channel,
            @RequestParam(required=false) String configType,@RequestParam(required=false) String status,
            @RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="20") int pageSize) {
        var page=configService.list(projectId,merchantNo,platform,channel,configType,status,pageNum,pageSize);
        return new TableDataInfo(page.items(),page.total());
    }
    @PreAuthorize("@ss.hasPermi('version:config:query') or @ss.hasPermi('aws:release:list')")
    @GetMapping("/{id}")
    public AjaxResult getInfo(@PathVariable long id) { return success(configService.get(id)); }
    @PreAuthorize("@ss.hasPermi('version:config:add') or @ss.hasPermi('aws:release:add')")
    @Log(title="版本配置",businessType=BusinessType.INSERT)
    @PostMapping
    public AjaxResult add(@RequestBody LegacyVersionConfigRequest request) { return success(configService.create(request)); }
    @PreAuthorize("@ss.hasPermi('version:config:edit') or @ss.hasPermi('aws:release:edit')")
    @Log(title="版本配置",businessType=BusinessType.UPDATE)
    @PutMapping
    public AjaxResult edit(@RequestBody LegacyVersionConfigRequest request) { return success(configService.edit(request)); }
    @PreAuthorize("@ss.hasPermi('version:config:publish') or @ss.hasPermi('aws:release:publish')")
    @Log(title="版本配置",businessType=BusinessType.UPDATE)
    @PutMapping("/{id}/publish")
    public AjaxResult publish(@PathVariable long id) { return success(configService.publish(id)); }
    @PreAuthorize("@ss.hasPermi('version:config:edit') or @ss.hasPermi('aws:release:offline')")
    @Log(title="版本配置",businessType=BusinessType.UPDATE)
    @PostMapping("/{id}/offline")
    public AjaxResult offline(@PathVariable long id) { return success(configService.offline(id)); }
    @PreAuthorize("@ss.hasPermi('version:config:add') or @ss.hasPermi('aws:release:add')")
    @Log(title="版本配置",businessType=BusinessType.INSERT)
    @PostMapping("/{id}/copy")
    public AjaxResult copy(@PathVariable long id) { return success(configService.copy(id)); }
    @PreAuthorize("@ss.hasPermi('version:config:remove') or @ss.hasPermi('aws:release:remove')")
    @Log(title="版本配置",businessType=BusinessType.DELETE)
    @DeleteMapping("/{ids}")
    public AjaxResult remove(@PathVariable Long[] ids) { configService.delete(ids);return success(); }

    @ExceptionHandler(StorageFailure.class)
    public ResponseEntity<AjaxResult> failure(StorageFailure failure,HttpServletRequest request) {
        var body=AjaxResult.error(failure.getMessage());
        body.put("code",failure.status().value());body.put("errorCode",failure.code());
        body.put("detail",failure.detail());body.put("requestId",request.getAttribute("requestId"));
        return ResponseEntity.status(failure.status()).body(body);
    }
    @ExceptionHandler({HttpMessageNotReadableException.class,MethodArgumentTypeMismatchException.class,ServletRequestBindingException.class})
    public ResponseEntity<AjaxResult> invalid(HttpServletRequest request) { return failure(StorageFailure.invalidRelease(),request); }
}
