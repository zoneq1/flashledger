package com.flashledger.verify.dto;

/**
 * 核销结果视图：orderId 用字符串返回，避免前端长整型精度丢失。
 */
public record VerifyVO(
        String orderId,
        Integer status,
        String useTime
) {
}
