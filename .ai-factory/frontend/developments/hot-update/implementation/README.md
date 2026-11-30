# 热更新模块 — 前端实现说明

将 `src/` 下文件复制到 RuoYi-Vue3 项目对应目录。

## 复制清单

| 源 | 目标 |
|---|---|
| `src/api/version/*.ts` | `ruoyi-ui/src/api/version/` |
| `src/views/version/**` | `ruoyi-ui/src/views/version/` |

## 路由

菜单 SQL 已配置 `component: version/merchant/index` 与 `version/config/index`，执行 `version_menu.sql` 后刷新权限即可，无需手改 router（RuoYi 动态路由）。

## 依赖

沿用 RuoYi 内置：`element-plus`、`@/utils/request`、权限指令 `v-hasPermi`。
