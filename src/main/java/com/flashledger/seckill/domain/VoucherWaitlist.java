package com.flashledger.seckill.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 秒杀候补队列实体。
 */
@TableName("tb_voucher_waitlist")
public class VoucherWaitlist {

    private static final int STATUS_WAITING = 0;
    private static final int STATUS_CONVERTED = 1;
    private static final int STATUS_CANCELLED = 2;
    private static final int STATUS_EXPIRED = 3;

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long voucherId;
    private Long userId;
    private Integer status;
    private Long orderId;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getVoucherId() {
        return voucherId;
    }

    public void setVoucherId(Long voucherId) {
        this.voucherId = voucherId;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public Integer getStatus() {
        return status;
    }

    public void setStatus(Integer status) {
        this.status = status;
    }

    public Long getOrderId() {
        return orderId;
    }

    public void setOrderId(Long orderId) {
        this.orderId = orderId;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }

    public LocalDateTime getUpdateTime() {
        return updateTime;
    }

    public void setUpdateTime(LocalDateTime updateTime) {
        this.updateTime = updateTime;
    }

    public static int statusWaiting() {
        return STATUS_WAITING;
    }

    public static int statusConverted() {
        return STATUS_CONVERTED;
    }

    public static int statusCancelled() {
        return STATUS_CANCELLED;
    }

    public static int statusExpired() {
        return STATUS_EXPIRED;
    }
}
