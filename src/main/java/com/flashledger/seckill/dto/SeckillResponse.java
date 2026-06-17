package com.flashledger.seckill.dto;

/**
 * 秒杀接口响应：订单号以字符串返回，避免前端 Number 精度丢失。
 */
public record SeckillResponse(String orderId, String status, boolean duplicated) {
}