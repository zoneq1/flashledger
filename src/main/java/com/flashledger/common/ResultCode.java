package com.flashledger.common;

/**
 * 业务返回码，与设计文档 §5.4 保持一致。
 * <p>code 表达领域语义，httpStatus 表达传输层语义，由全局异常处理统一映射。</p>
 */
public enum ResultCode {

    SUCCESS(0, "成功", 200),
    PARAM_INVALID(40001, "参数非法", 400),
    UNAUTHORIZED(40100, "未登录或 token 失效", 401),
    FORBIDDEN(40300, "无权限", 403),
    VOUCHER_NOT_OWNED(40303, "券不属于当前商户", 403),
    NOT_FOUND(40400, "资源不存在", 404),
    DUPLICATE_JOIN(40901, "重复参与", 409),
    STOCK_EXHAUSTED(40902, "库存不足或活动结束", 409),
    STATUS_NOT_ALLOWED(40903, "状态不允许该操作", 409),
    ALREADY_VERIFIED(40904, "券已核销", 409),
    VERIFY_PROCESSING(40905, "券核销处理中", 409),
    RATE_LIMITED(42900, "触发限流", 429),
    SYSTEM_ERROR(50000, "系统异常", 500),
    DEPENDENCY_UNAVAILABLE(50300, "依赖不可用", 503);

    private final int code;
    private final String msg;
    private final int httpStatus;

    ResultCode(int code, String msg, int httpStatus) {
        this.code = code;
        this.msg = msg;
        this.httpStatus = httpStatus;
    }

    public int getCode() {
        return code;
    }

    public String getMsg() {
        return msg;
    }

    public int getHttpStatus() {
        return httpStatus;
    }
}