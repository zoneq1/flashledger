package com.flashledger.infra.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 本地消息写入服务：由业务事务调用，保证业务写入与消息入表同事务。
 */
@Service
public class OutboxService {

    private final OutboxMessageMapper outboxMessageMapper;
    private final ObjectMapper objectMapper;

    public OutboxService(OutboxMessageMapper outboxMessageMapper, ObjectMapper objectMapper) {
        this.outboxMessageMapper = outboxMessageMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 写入一条待投递消息；同一 bizType + bizId 重复调用时幂等忽略。
     */
    public void save(String bizType, String bizId, Object payload) {
        String json;
        try {
            json = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new BizException(ResultCode.SYSTEM_ERROR, "本地消息序列化失败");
        }
        outboxMessageMapper.insertIgnore(bizType, bizId, json, LocalDateTime.now());
    }
}
