-- W6-A：商户账号启停与一店一商户约束。
-- status 仅商户账号使用：1 启用，0 停用；shop_id 唯一索引允许多个 NULL（普通用户与管理员不绑定店铺）。

ALTER TABLE `tb_user`
    ADD COLUMN `status` TINYINT NOT NULL DEFAULT 1 COMMENT '1 启用，0 停用（仅商户使用）' AFTER `shop_id`;

ALTER TABLE `tb_user`
    ADD UNIQUE KEY `uk_shop_id` (`shop_id`);
