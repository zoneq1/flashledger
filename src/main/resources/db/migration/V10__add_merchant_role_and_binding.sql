-- W5-C：新增商户角色与店铺绑定。
-- 0 普通用户，1 管理员，2 商户；商户账号通过 shop_id 绑定唯一下属店铺。

ALTER TABLE `tb_user`
    MODIFY COLUMN `role` TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '0 普通用户，1 管理员，2 商户';

ALTER TABLE `tb_user`
    ADD COLUMN `shop_id` BIGINT UNSIGNED NULL COMMENT '商户绑定店铺，仅 role=2 使用' AFTER `role`;

-- 演示商户：手机号 13700000000，固定验证码登录后 role=2，绑定店铺 1
INSERT INTO `tb_user` (`phone`, `password`, `nick_name`, `icon`, `role`, `shop_id`)
VALUES ('13700000000', '', '商户管理员', '', 2, 1)
ON DUPLICATE KEY UPDATE `role` = 2, `shop_id` = 1;
