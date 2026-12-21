package com.hmdp.config;

import com.hmdp.dto.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * @author CHEN
 * @date 2022/10/07
 */
@Slf4j
@RestControllerAdvice
public class WebExceptionAdvice {

    @ExceptionHandler({RedisConnectionFailureException.class, QueryTimeoutException.class})
    public Result handleUnavailable(RuntimeException failure) {
        log.warn("请求依赖暂不可用，异常类型 {}", failure.getClass().getSimpleName());
        return Result.fail("服务暂时不可用，如已提交抢券请先核对订单");
    }

    @ExceptionHandler(RuntimeException.class)
    public Result handleRuntimeException(RuntimeException e) {
        log.error(e.toString(), e);
        return Result.fail("服务器异常");
    }
}
