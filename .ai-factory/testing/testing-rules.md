# 测试规范

Cursor 自动测试必须尽量执行：

```bash
mvn test
mvn package
npm run build
npm run test
docker compose up -d
```

失败最多自动修复 3 轮。
