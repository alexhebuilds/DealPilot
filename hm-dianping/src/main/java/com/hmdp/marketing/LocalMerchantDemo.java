package com.hmdp.marketing;

import com.hmdp.dto.Result;
import com.hmdp.utils.RedisConstants;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** 仅用于独立本机演示库，账号由进程指定，客户端不能选用户。 */
@RestController
@ConditionalOnProperty(name = "hmdp.local-demo.enabled", havingValue = "true")
public class LocalMerchantDemo {
    @Resource private JdbcTemplate db;
    @Resource private StringRedisTemplate redis;
    @Value("${hmdp.local-demo.user-id}") private long userId;

    @Value("${hmdp.local-demo.consumer-id:0}") private long consumerId;

    @PostMapping("/local-demo/consumer")
    public Result consumer(HttpServletRequest request) {
        return login(request, consumerId, false);
    }

    @PostMapping("/local-demo/merchant")
    public Result enter(HttpServletRequest request) {
        return login(request, userId, true);
    }

    private Result login(HttpServletRequest request, long userId, boolean merchant) {
        if (userId <= 0 || !"127.0.0.1".equals(request.getRemoteAddr())
                || !"http://127.0.0.1:8080".equals(request.getHeader("Origin"))
                || !"demo".equals(request.getHeader("X-Hmdp-Demo"))) {
            return Result.fail("仅支持本机演示页");
        }
        Integer count = db.queryForObject(merchant ? "SELECT COUNT(*) FROM merchant_shop m JOIN tb_user u ON m.user_id=u.id " +
                "WHERE m.user_id=? AND m.role='DEMO'" :
                "SELECT COUNT(*) FROM tb_user u WHERE u.id=? AND NOT EXISTS " +
                "(SELECT 1 FROM merchant_shop m WHERE m.user_id=u.id)", Integer.class, userId);
        if (count == null || count != 1) return Result.fail("演示账号未配置");
        String token = UUID.randomUUID().toString().replace("-", "");
        String key = RedisConstants.LOGIN_USER_KEY + token;
        redis.opsForHash().putAll(key, Collections.singletonMap("id", Long.toString(userId)));
        redis.expire(key, 30, TimeUnit.MINUTES);
        return Result.ok(token);
    }
}
