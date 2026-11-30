# 热更新模块 — 后端实现说明

将 `src/main/java` 与 `src/main/resources` 合并到 RuoYi 业务模块（建议 `ruoyi-admin` 或独立 `ruoyi-version` 模块）。

## 包名

默认 `com.ruoyi.version`，可按项目扫描结果调整。

## 合并步骤

1. 执行 Flyway：`sql/V1.0.0__create_version_tables.sql`
2. 执行菜单：`sql/version_menu.sql`
3. 复制 Java / Mapper XML
4. 配置 Nacos（可选）：`version.cache.ttl-seconds=300`
5. 客户端接口 `/api/v1/version` 加入 Spring Security 匿名白名单，例如：

```java
.antMatchers("/api/v1/version").permitAll()
```

## 目录

```txt
implementation/
  sql/
  java/com/ruoyi/version/
  resources/mapper/version/
```
