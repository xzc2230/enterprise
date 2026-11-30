# Cursor 第一次使用指令

请严格执行：

1. 先读取：
   - `.ai-factory/AI_DEVELOPMENT_RULES.md`
   - `.ai-factory/AI_WORKFLOW.md`
   - `.ai-factory/FACTORY_POLICY.md`
   - `.ai-factory/factory/project-mode.yml`
   - `.ai-factory/guide/00-首次使用说明.md`

2. 判断项目模式：
   - `project_mode: existing`：只扫描已有项目，生成规范和扫描报告，不写业务代码。
   - `project_mode: new`：只生成项目初始化方案，不直接写代码。

3. 所有开发行为必须走 AI Factory Gatekeeper：
   - 缺需求禁止开发
   - 缺 API 设计禁止开发
   - 缺 Backend Design 禁止开发
   - 缺 Frontend Design 禁止开发
   - 状态不是 approved 禁止开发
   - 缺 Code Review 禁止进入验收
   - 缺验收报告禁止标记 done
   - 缺 Release Review 禁止发布

4. 本次只输出：
   - 当前项目模式判断
   - Gatekeeper 检查结果
   - 下一步执行计划
   - 需要生成/更新的文档清单
   - 需要人工确认的问题

5. 禁止：
   - 不要写业务代码
   - 不要改数据库
   - 不要删除文件
   - 不要格式化全项目
   - 不要修改生产配置
