-- 版本管理菜单与按钮权限（RuoYi sys_menu）
-- menu_id 请按项目空闲 ID 调整，示例从 2100 起

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query, route_name, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, update_by, update_time, remark)
VALUES (2100, '版本管理', 0, 6, 'version', NULL, NULL, '', 1, 0, 'M', '0', '0', '', 'guide', 'admin', sysdate(), '', NULL, '热更新强更');

INSERT INTO sys_menu VALUES (2101, '商户接口配置', 2100, 1, 'merchant', 'version/merchant/index', NULL, '', 1, 0, 'C', '0', '0', 'version:merchant:list', 'link', 'admin', sysdate(), '', NULL, '');
INSERT INTO sys_menu VALUES (2102, '版本号管理', 2100, 2, 'config', 'version/config/index', NULL, '', 1, 0, 'C', '0', '0', 'version:config:list', 'edit', 'admin', sysdate(), '', NULL, '');

INSERT INTO sys_menu VALUES (2103, '商户查询', 2101, 1, '', NULL, NULL, '', 1, 0, 'F', '0', '0', 'version:merchant:query', '#', 'admin', sysdate(), '', NULL, '');
INSERT INTO sys_menu VALUES (2104, '商户新增', 2101, 2, '', NULL, NULL, '', 1, 0, 'F', '0', '0', 'version:merchant:add', '#', 'admin', sysdate(), '', NULL, '');
INSERT INTO sys_menu VALUES (2105, '商户修改', 2101, 3, '', NULL, NULL, '', 1, 0, 'F', '0', '0', 'version:merchant:edit', '#', 'admin', sysdate(), '', NULL, '');
INSERT INTO sys_menu VALUES (2106, '商户删除', 2101, 4, '', NULL, NULL, '', 1, 0, 'F', '0', '0', 'version:merchant:remove', '#', 'admin', sysdate(), '', NULL, '');

INSERT INTO sys_menu VALUES (2110, '版本查询', 2102, 1, '', NULL, NULL, '', 1, 0, 'F', '0', '0', 'version:config:query', '#', 'admin', sysdate(), '', NULL, '');
INSERT INTO sys_menu VALUES (2111, '版本新增', 2102, 2, '', NULL, NULL, '', 1, 0, 'F', '0', '0', 'version:config:add', '#', 'admin', sysdate(), '', NULL, '');
INSERT INTO sys_menu VALUES (2112, '版本修改', 2102, 3, '', NULL, NULL, '', 1, 0, 'F', '0', '0', 'version:config:edit', '#', 'admin', sysdate(), '', NULL, '');
INSERT INTO sys_menu VALUES (2113, '版本删除', 2102, 4, '', NULL, NULL, '', 1, 0, 'F', '0', '0', 'version:config:remove', '#', 'admin', sysdate(), '', NULL, '');
INSERT INTO sys_menu VALUES (2114, '版本发布', 2102, 5, '', NULL, NULL, '', 1, 0, 'F', '0', '0', 'version:config:publish', '#', 'admin', sysdate(), '', NULL, '');
