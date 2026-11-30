# Figma 接入规则

## 来源优先级

| 内容 | 优先级 |
|---|---|
| UI 视觉、布局、颜色、间距 | Figma |
| 业务逻辑、权限、流程 | requirements |
| 接口字段、请求/返回 | api/openapi |
| loading/empty/error/timeout | frontend docs |

Figma 更新时，Cursor 只能先输出变更报告，不允许直接改 Vue。
