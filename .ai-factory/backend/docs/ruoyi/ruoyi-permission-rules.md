# RuoYi 权限规范

管理后台沿用 RuoYi 权限体系，不重造 RBAC。

## 后端

```java
@PreAuthorize("@ss.hasPermi('system:user:list')")
```

## 前端

```vue
v-hasPermi="['system:user:add']"
```

## 禁止

- 新建另一套 admin_user/admin_role
- 绕过 RuoYi 权限注解
- 前端自己写一套权限系统
- 接口无权限码直接上线
