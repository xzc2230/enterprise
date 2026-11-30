# Cursor AI Software Factory Enterprise v1.0 Full

这是完整企业版规则仓库，采用独立目录 `.ai-factory/`，不会污染现有项目目录。

## 第一次使用

把本包解压到项目根目录后，在 Cursor 输入：

```txt
请读取 .ai-factory/FIRST_PROMPT.md，并严格按里面的流程执行。
```

## 根目录入口规则

本包包含：

```txt
.cursor/rules/ai-factory-entry.mdc
```

只要项目存在 `.ai-factory/`，Cursor 必须强制走 AI Factory 流程。任何开发、修改、重构、接口变更、Figma 同步、发布检查，都不能绕过 `.ai-factory/FACTORY_POLICY.md`。


requirements/ 只放产品需求

backend/developments/ 只放后端设计


frontend/developments/ 只放前端设计


architecture/ 只放架构评审

