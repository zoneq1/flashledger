package com.flashledger.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.user.domain.AuthAuditLog;
import org.apache.ibatis.annotations.Mapper;

/**
 * 鉴权审计日志 Mapper。
 */
@Mapper
public interface AuthAuditMapper extends BaseMapper<AuthAuditLog> {
}
