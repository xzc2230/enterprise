# AI Factory Gatekeeper Policy

## 1. Gatekeeper 目标

任何开发修改都不能绕过 AI Factory。

用户提出“帮我开发/修改/修复/重构/对接/发布”时，Cursor 必须先做门禁检查。

## 2. 必查项

| 检查项 | 文件/状态 | 未通过时 |
|---|---|---|
| 需求 | `.ai-factory/requirements/FEATURE-xxx.md` | 禁止开发 |
| API 设计 | `.ai-factory/api/contracts/FEATURE-xxx-api-design.md` | 禁止开发 |
| Backend Design | `.ai-factory/backend/developments/FEATURE-xxx/00-backend-design.md` | 禁止后端开发 |
| Frontend Design | `.ai-factory/frontend/developments/FEATURE-xxx/00-frontend-design.md` | 禁止前端开发 |
| 状态 | `status: approved` | 禁止开发 |
| Code Review | `*-code-review-report.md` | 禁止验收 |
| 验收报告 | `*-acceptance-report.md` | 禁止 done |
| Release Review | `.ai-factory/release/` | 禁止发布 |

## 3. 禁止时必须说明

Cursor 不能只说“禁止开发”。必须输出：

```txt
AI Factory Gatekeeper

当前操作：开发/修改/发布 FEATURE-xxx

状态：Blocked

原因：
1. 缺少 xxx
2. 当前状态是 draft，不是 approved

缺失文件：
- .ai-factory/requirements/FEATURE-xxx.md

为什么禁止：
- 没有需求文档无法判断业务边界
- 没有设计文档会导致 Cursor 直接猜代码

下一步：
1. 复制 .ai-factory/requirements/feature-requirement-template.md
2. 填写需求
3. 执行 requirement-review Skill

推荐 Skill：
- requirement-review
```

## 4. 状态机

```txt
draft -> reviewing -> approved -> coding -> testing -> code_review -> acceptance -> done
```

## 5. 允许执行的 Skill

| 状态 | 允许 Skill |
|---|---|
| draft | requirement-review |
| reviewing | architecture-review, api-design, db-design |
| approved | java-developer, vue-developer, frontend-api-integration |
| coding | auto-test |
| testing | code-review, security-review |
| code_review | acceptance |
| acceptance | release-review |
| done | 禁止重复开发 |

## 6. 自动创建建议

如果缺需求，Cursor 可以建议：

```txt
是否创建 .ai-factory/requirements/FEATURE-xxx.md？
```

但不能直接开发。
## 7. Blocked 输出必须包含的固定字段

当禁止开发、禁止修改、禁止发布时，必须明确回答：

```txt
缺少什么文件：
- 具体缺失路径

为什么禁止：
- 说明该文件/状态用于控制什么风险

下一步怎么做：
- 给出具体操作

推荐 Skill：
- 给出应执行的 Skill 名称
```

不得只说“禁止开发”或“无法继续”。
