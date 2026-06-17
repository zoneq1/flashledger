package com.flashledger.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.order.domain.VoucherOrder;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 订单 Mapper，批量插入使用 INSERT IGNORE 处理重复消息。
 */
@Mapper
public interface VoucherOrderMapper extends BaseMapper<VoucherOrder> {

    @Insert("<script>"
            + "INSERT IGNORE INTO tb_voucher_order "
            + "(id, user_id, voucher_id, amount, status, create_time) VALUES "
            + "<foreach collection='list' item='item' separator=','>"
            + "(#{item.id}, #{item.userId}, #{item.voucherId}, #{item.amount}, #{item.status}, #{item.createTime})"
            + "</foreach>"
            + "</script>")
    int insertIgnoreBatch(@Param("list") List<VoucherOrder> list);
}