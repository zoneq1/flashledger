-- W2-E 修正：V3 用固定 id=2 插管理员，已有演示数据占用 id=2 时会把普通用户误升为管理员。
-- 这里按唯一手机号补管理员，并撤销 id=2 上非管理员账号的角色。

UPDATE `tb_user` SET `role` = 0 WHERE `id` = 2 AND `phone` <> '13900000000';

INSERT INTO `tb_user` (`phone`, `password`, `nick_name`, `icon`, `role`)
VALUES ('13900000000', '', '管理员', '', 1)
ON DUPLICATE KEY UPDATE `role` = 1;