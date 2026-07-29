package com.flashledger.order.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.web.AuthContext;
import com.flashledger.order.dto.AdminOrderPageVO;
import com.flashledger.order.dto.AdminOrderRow;
import com.flashledger.order.dto.AdminOrderVO;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.shop.mapper.ShopMapper;
import com.flashledger.user.domain.User;
import com.flashledger.user.mapper.UserMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 管理端全平台订单查询：仅管理员可访问，支持按店铺、状态、下单自然日筛选分页。
 */
@Service
public class AdminOrderService {

    private static final int ADMIN_ROLE = 1;
    private static final DateTimeFormatter FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final VoucherOrderMapper voucherOrderMapper;
    private final ShopMapper shopMapper;
    private final UserMapper userMapper;

    public AdminOrderService(VoucherOrderMapper voucherOrderMapper,
                             ShopMapper shopMapper,
                             UserMapper userMapper) {
        this.voucherOrderMapper = voucherOrderMapper;
        this.shopMapper = shopMapper;
        this.userMapper = userMapper;
    }

    /**
     * 全平台订单分页：shopId/date/status 均可选，缺省表示不限；按下单时间倒序。
     */
    public AdminOrderPageVO page(Long shopId, LocalDate date, Integer status, int pageNo, int size) {
        requireAdmin();
        if (shopId != null && shopMapper.selectById(shopId) == null) {
            throw new BizException(ResultCode.NOT_FOUND, "店铺不存在");
        }
        if (status != null && (status < 1 || status > 6)) {
            throw new BizException(ResultCode.PARAM_INVALID, "status 取值 1-6");
        }
        int safePage = Math.max(pageNo, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);
        LocalDateTime start = date == null ? null : date.atStartOfDay();
        LocalDateTime end = date == null ? null : date.plusDays(1).atStartOfDay();
        Page<AdminOrderRow> page = voucherOrderMapper.selectAdminOrderPage(
                new Page<>(safePage, safeSize), shopId, start, end, status);
        List<AdminOrderVO> records = new ArrayList<>(page.getRecords().size());
        for (AdminOrderRow row : page.getRecords()) {
            records.add(new AdminOrderVO(
                    row.getShopId(),
                    row.getShopName(),
                    row.getUserId() == null ? null : String.valueOf(row.getUserId()),
                    row.getOrderId() == null ? null : String.valueOf(row.getOrderId()),
                    row.getVoucherTitle(),
                    row.getAmount(),
                    row.getStatus(),
                    format(row.getCreateTime()),
                    format(row.getPayTime()),
                    format(row.getUseTime()),
                    format(row.getRefundTime()),
                    row.getRefundId() == null ? null : String.valueOf(row.getRefundId()),
                    row.getRefundStatus(),
                    row.getRefundReason()));
        }
        return new AdminOrderPageVO(records, page.getTotal(), safePage, safeSize);
    }

    private void requireAdmin() {
        Long userId = AuthContext.getUserId();
        if (userId == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        if (!Integer.valueOf(ADMIN_ROLE).equals(user.getRole())) {
            throw new BizException(ResultCode.FORBIDDEN);
        }
    }

    private String format(LocalDateTime time) {
        return time == null ? null : time.format(FORMATTER);
    }
}
