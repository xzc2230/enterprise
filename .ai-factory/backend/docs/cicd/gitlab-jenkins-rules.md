# GitLab + Jenkins CI/CD 规范

## 分支

```txt
main/master
release/*
develop
feature/*
hotfix/*
```

## 流水线

```txt
拉代码
↓
后端 mvn test/package
↓
前端 npm install/build
↓
Docker build
↓
推送镜像
↓
部署测试环境
↓
健康检查
↓
人工确认
↓
生产发布
```

## Docker Tag

```txt
服务名:环境-分支-commitId-时间
```

生产发布必须人工确认。
