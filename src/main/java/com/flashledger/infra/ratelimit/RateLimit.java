package com.flashledger.infra.ratelimit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记需要做滑动窗口限流的方法。
 * <p>scene 用于隔离不同接口的限流键，避免秒杀与后续写接口共用一个窗口。</p>
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RateLimit {

    /**
     * 限流场景名，参与 Redis key 拼接。
     */
    String scene() default "default";
}
