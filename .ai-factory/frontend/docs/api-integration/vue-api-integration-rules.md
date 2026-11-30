# Vue API 对接规范

没有 API 时：

- 静态页面
- mock 数据放 src/mocks
- api 占位放 src/api
- 类型先放 src/types
- 页面禁止硬编码假数据

有 API 后：

- 按 OpenAPI 对接
- 页面不直接 axios
- mock 切真实接口
- 保留 loading/empty/error/timeout
