-- W2-E：管理端角色。0 普通用户，1 管理员。
-- 管理员账号用于 DLQ 重放等运维接口，走真实登录 + 角色校验，不再使用静态 token。

ALTER TABLE `tb_user`
    ADD COLUMN `role` TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '0 普通用户，1 管理员' AFTER `nick_name`;

-- 演示管理员：手机号 13900000000，固定验证码登录后 role=1
INSERT INTO `tb_user` (`id`, `phone`, `password`, `nick_name`, `icon`, `role`)
VALUES (2, '13900000000', '', '管理员', '', 1)
ON DUPLICATE KEY UPDATE `role` = 1;