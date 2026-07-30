-- 鉴权审计日志：记录登录成功/失败、刷新、登出与会话撤销，手机号只存脱敏值
CREATE TABLE tb_auth_audit_log (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    user_id     BIGINT UNSIGNED NULL COMMENT '用户 id，登录失败时可能为空',
    phone       VARCHAR(20)     NULL COMMENT '脱敏手机号',
    action      VARCHAR(32)     NOT NULL COMMENT '动作：LOGIN_SUCCESS/LOGIN_FAIL/REFRESH/LOGOUT/REVOKE',
    result      VARCHAR(16)     NOT NULL COMMENT '结果：SUCCESS/FAIL',
    ip          VARCHAR(64)     NULL COMMENT '客户端 IP',
    user_agent  VARCHAR(255)    NULL COMMENT 'User-Agent',
    trace_id    VARCHAR(64)     NULL COMMENT '链路追踪 id',
    detail      VARCHAR(255)    NULL COMMENT '详情',
    create_time DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '发生时间',
    PRIMARY KEY (id),
    KEY idx_user_time (user_id, create_time),
    KEY idx_action_time (action, create_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '鉴权审计日志';
