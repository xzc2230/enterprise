package com.ruoyi.common.core.page;

import com.ruoyi.common.utils.ServletUtils;

public final class TableSupport {

    public static final String PAGE_NUM = "pageNum";
    public static final String PAGE_SIZE = "pageSize";

    private TableSupport() {
    }

    public static PageDomain buildPageRequest() {
        PageDomain page = new PageDomain();
        page.setPageNum(ServletUtils.getParameterToInt(PAGE_NUM, 1));
        page.setPageSize(ServletUtils.getParameterToInt(PAGE_SIZE, 10));
        return page;
    }
}
