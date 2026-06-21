package com.flashledger.reconcile.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 对账快照，对应 {@code tb_reconcile_snapshot}。
 */
@TableName("tb_reconcile_snapshot")
public class ReconcileSnapshot {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long voucherId;
    private LocalDateTime statTime;
    private Integer initStock;
    private Integer dbSold;
    private Integer redisStock;
    private Integer inFlight;
    private Integer diff;
    private String diffType;
    private String detail;
    private LocalDateTime createTime;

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

    public LocalDateTime getStatTime() {
        return statTime;
    }

    public void setStatTime(LocalDateTime statTime) {
        this.statTime = statTime;
    }

    public Integer getInitStock() {
        return initStock;
    }

    public void setInitStock(Integer initStock) {
        this.initStock = initStock;
    }

    public Integer getDbSold() {
        return dbSold;
    }

    public void setDbSold(Integer dbSold) {
        this.dbSold = dbSold;
    }

    public Integer getRedisStock() {
        return redisStock;
    }

    public void setRedisStock(Integer redisStock) {
        this.redisStock = redisStock;
    }

    public Integer getInFlight() {
        return inFlight;
    }

    public void setInFlight(Integer inFlight) {
        this.inFlight = inFlight;
    }

    public Integer getDiff() {
        return diff;
    }

    public void setDiff(Integer diff) {
        this.diff = diff;
    }

    public String getDiffType() {
        return diffType;
    }

    public void setDiffType(String diffType) {
        this.diffType = diffType;
    }

    public String getDetail() {
        return detail;
    }

    public void setDetail(String detail) {
        this.detail = detail;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }
}