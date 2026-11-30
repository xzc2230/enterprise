package com.ruoyi.common.core.controller;

import com.ruoyi.auth.security.LoginUser;
import com.github.pagehelper.PageHelper;
import com.github.pagehelper.PageInfo;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.PageDomain;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.common.core.page.TableSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

public abstract class BaseController {

    protected final Logger logger = LoggerFactory.getLogger(getClass());

    protected void startPage() {
        PageDomain page = TableSupport.buildPageRequest();
        PageHelper.startPage(page.getPageNum(), page.getPageSize());
    }

    protected TableDataInfo getDataTable(List<?> list) {
        TableDataInfo rsp = new TableDataInfo();
        rsp.setRows(list);
        rsp.setTotal(new PageInfo<>(list).getTotal());
        return rsp;
    }

    protected AjaxResult success() {
        return AjaxResult.success();
    }

    protected AjaxResult success(Object data) {
        return AjaxResult.success(data);
    }

    protected AjaxResult toAjax(int rows) {
        return rows > 0 ? AjaxResult.success() : AjaxResult.error("操作失败");
    }

    protected String getUsername() {
        return LoginUser.required().username();
    }
}
