package com.flashledger.infra.web;

import com.flashledger.common.BizException;
import com.flashledger.common.Result;
import com.flashledger.common.ResultCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全局异常处理：业务异常、参数校验异常、兜底异常统一转为 {@link Result}。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<Result<Void>> handleBizException(BizException e) {
        ResultCode resultCode = e.getResultCode();
        log.warn("业务异常 code={} msg={}", resultCode.getCode(), e.getMessage());
        return ResponseEntity.status(resultCode.getHttpStatus())
                .body(Result.fail(resultCode, e.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Result<Void>> handleValidationException(MethodArgumentNotValidException e) {
        FieldError fieldError = e.getBindingResult().getFieldError();
        String msg = fieldError == null
                ? ResultCode.PARAM_INVALID.getMsg()
                : fieldError.getField() + ": " + fieldError.getDefaultMessage();
        log.warn("参数校验失败 msg={}", msg);
        return ResponseEntity.status(ResultCode.PARAM_INVALID.getHttpStatus())
                .body(Result.fail(ResultCode.PARAM_INVALID, msg));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Result<Void>> handleNotFoundException(NoResourceFoundException e) {
        log.warn("资源不存在 path={}", e.getResourcePath());
        return ResponseEntity.status(ResultCode.NOT_FOUND.getHttpStatus())
                .body(Result.fail(ResultCode.NOT_FOUND));
    }

    @ExceptionHandler({
            MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class
    })
    public ResponseEntity<Result<Void>> handleBadRequest(Exception e) {
        log.warn("请求参数不合法: {}", e.getMessage());
        return ResponseEntity.status(ResultCode.PARAM_INVALID.getHttpStatus())
                .body(Result.fail(ResultCode.PARAM_INVALID));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleException(Exception e) {
        log.error("未处理异常", e);
        return ResponseEntity.status(ResultCode.SYSTEM_ERROR.getHttpStatus())
                .body(Result.fail(ResultCode.SYSTEM_ERROR));
    }
}