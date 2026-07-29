package com.flashledger.refund.service;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.web.AuthContext;
import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.refund.domain.RefundOrder;
import com.flashledger.refund.dto.RefundAbandonVO;
import com.flashledger.refund.mapper.RefundAbandonAuditMapper;
import com.flashledger.refund.mapper.RefundOrderMapper;
import com.flashledger.settle.service.SettlementService;
import com.flashledger.user.domain.User;
import com.flashledger.user.mapper.UserMapper;
import com.flashledger.voucher.mapper.VoucherMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;

/**
 * 退款失败人工放弃：订单从退款中恢复到原已支付/已核销状态，退款单保持失败待人工并记录放弃原因。
 * <p>放弃不补库存、不发消息；恢复为已核销时按核销撤销同口径重算当日草稿（已确认日结不覆盖）。</p>
 */
@Service
public class RefundAbandonService {

    private static final Logger log = LoggerFactory.getLogger(RefundAbandonService.class);
    private static final int ADMIN_ROLE = 1;
    private static final int MAX_REASON_LENGTH = 255;

    private final VoucherOrderMapper orderMapper;
    private final RefundOrderMapper refundOrderMapper;
    private final RefundAbandonAuditMapper auditMapper;
    private final VoucherMapper voucherMapper;
    private final SettlementService settlementService;
    private final UserMapper userMapper;
    private final TransactionTemplate transactionTemplate;

    public RefundAbandonService(VoucherOrderMapper orderMapper,
                                RefundOrderMapper refundOrderMapper,
                                RefundAbandonAuditMapper auditMapper,
                                VoucherMapper voucherMapper,
                                SettlementService settlementService,
                                UserMapper userMapper,
                                TransactionTemplate transactionTemplate) {
        this.orderMapper = orderMapper;
        this.refundOrderMapper = refundOrderMapper;
        this.auditMapper = auditMapper;
        this.voucherMapper = voucherMapper;
        this.settlementService = settlementService;
        this.userMapper = userMapper;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 管理员放弃退款失败订单：仅订单退款中且退款单失败待人工可执行。
     */
    public RefundAbandonVO abandon(Long orderId, String reason) {
        Long operatorId = requireAdmin();
        String normalizedReason = normalizeReason(reason);
        VoucherOrder order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        RefundOrder refund = refundOrderMapper.selectByOrderId(orderId);
        if (refund == null) {
            throw new BizException(ResultCode.NOT_FOUND, "退款单不存在");
        }
        if (isAbandoned(order, refund)) {
            return toVO(order, refund);
        }
        if (!Integer.valueOf(2).equals(refund.getStatus())
                || !Integer.valueOf(0).equals(refund.getStockBacked())) {
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED,
                    "仅退款失败待人工的退款单可放弃");
        }
        if (!Integer.valueOf(5).equals(order.getStatus())) {
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "仅退款中订单可放弃退款");
        }
        int targetStatus = order.getUseTime() == null ? 2 : 3;
        LocalDateTime now = LocalDateTime.now();
        RefundAbandonVO result = transactionTemplate.execute(status -> {
            int restored = orderMapper.restoreAfterRefundAbandon(orderId, targetStatus);
            if (restored == 0) {
                throw new BizException(ResultCode.STATUS_NOT_ALLOWED,
                        "订单状态已变化，请刷新后重试");
            }
            int marked = refundOrderMapper.markAbandoned(refund.getId(), normalizedReason, now);
            if (marked == 0) {
                throw new BizException(ResultCode.STATUS_NOT_ALLOWED,
                        "退款单状态已变化，请刷新后重试");
            }
            auditMapper.insert(orderId, refund.getId(), operatorId, normalizedReason,
                    targetStatus, now);
            if (targetStatus == 3 && order.getUseTime() != null) {
                Long shopId = voucherMapper.selectShopIdByVoucherId(order.getVoucherId());
                if (shopId != null) {
                    settlementService.rebuildDaily(shopId, order.getUseTime().toLocalDate());
                }
            }
            return new RefundAbandonVO(String.valueOf(orderId), targetStatus,
                    String.valueOf(refund.getId()), 2);
        });
        if (result == null) {
            throw new BizException(ResultCode.SYSTEM_ERROR, "放弃退款事务未返回结果");
        }
        log.info("退款失败人工放弃 orderId={} refundId={} operatorId={} restoredStatus={}",
                orderId, refund.getId(), operatorId, targetStatus);
        return result;
    }

    private boolean isAbandoned(VoucherOrder order, RefundOrder refund) {
        return Integer.valueOf(2).equals(refund.getStatus())
                && Integer.valueOf(0).equals(refund.getStockBacked())
                && (Integer.valueOf(2).equals(order.getStatus())
                || Integer.valueOf(3).equals(order.getStatus()));
    }

    private String normalizeReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw new BizException(ResultCode.PARAM_INVALID, "放弃原因不能为空");
        }
        String normalized = reason.trim();
        if (normalized.length() > MAX_REASON_LENGTH) {
            throw new BizException(ResultCode.PARAM_INVALID, "放弃原因最多 255 字");
        }
        return normalized;
    }

    private Long requireAdmin() {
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
        return userId;
    }

    private RefundAbandonVO toVO(VoucherOrder order, RefundOrder refund) {
        return new RefundAbandonVO(String.valueOf(order.getId()), order.getStatus(),
                String.valueOf(refund.getId()), refund.getStatus());
    }
}
