package com.flashledger.settle.listener;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.settle.service.SettlementService;
import org.apache.rocketmq.client.consumer.listener.ConsumeOrderlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeOrderlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerOrderly;
import org.apache.rocketmq.common.message.MessageExt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * 结算事件顺序消费者：SETTLE 消息只驱动草稿重算，按消息 useTime 归属日重算。
 * <p>消息体非法视为毒消息跳过（不重试）；重算异常返回 SUSPEND_CURRENT_QUEUE_A_MOMENT 触发 Broker 重投。</p>
 */
@Component
public class SettleConsumer implements MessageListenerOrderly {

    private static final Logger log = LoggerFactory.getLogger(SettleConsumer.class);

    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ObjectMapper objectMapper;
    private final SettlementService settlementService;

    public SettleConsumer(ObjectMapper objectMapper,
                          SettlementService settlementService) {
        this.objectMapper = objectMapper;
        this.settlementService = settlementService;
    }

    @Override
    public ConsumeOrderlyStatus consumeMessage(List<MessageExt> messages,
                                               ConsumeOrderlyContext context) {
        for (MessageExt message : messages) {
            Long shopId = null;
            try {
                JsonNode payload = objectMapper.readTree(message.getBody());
                JsonNode shopNode = payload.path("shopId");
                String useTimeText = payload.path("useTime").asText(null);
                if (!shopNode.canConvertToLong() || useTimeText == null || useTimeText.isBlank()) {
                    log.error("SETTLE 消息缺少 shopId/useTime，跳过不重试 msgId={} body={}",
                            message.getMsgId(), new String(message.getBody(), StandardCharsets.UTF_8));
                    continue;
                }
                shopId = shopNode.asLong();
                LocalDate statDate = LocalDateTime.parse(useTimeText, FORMATTER).toLocalDate();
                settlementService.rebuildDaily(shopId, statDate);
            } catch (IOException | DateTimeParseException e) {
                log.error("SETTLE 消息格式非法，跳过不重试 msgId={} body={}",
                        message.getMsgId(), new String(message.getBody(), StandardCharsets.UTF_8), e);
            } catch (RuntimeException e) {
                log.error("SETTLE 消息重算失败，返回重投 msgId={} shopId={}", message.getMsgId(), shopId, e);
                return ConsumeOrderlyStatus.SUSPEND_CURRENT_QUEUE_A_MOMENT;
            }
        }
        return ConsumeOrderlyStatus.SUCCESS;
    }
}
