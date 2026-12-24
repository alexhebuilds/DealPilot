package com.hmdp.controller;

import cn.hutool.crypto.digest.DigestUtil;
import com.hmdp.dto.Result;
import com.hmdp.utils.UserHolder;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/guide-preferences")
public class PreferenceController {
    private final StringRedisTemplate redis;

    public PreferenceController(StringRedisTemplate redis) { this.redis = redis; }

    private String key(String token, UUID session) {
        return "guide:prefs:" + UserHolder.getUser().getId() + ":" + DigestUtil.sha256Hex(token) + ":" + session;
    }

    @GetMapping("/{session}")
    public Result read(@RequestHeader("authorization") String token, @PathVariable UUID session) {
        return Result.ok(redis.opsForValue().get(key(token,session)));
    }

    @PostMapping("/{session}")
    public Result save(@RequestHeader("authorization") String token, @PathVariable UUID session,
                       @RequestBody String value) {
        if (!value.matches("(([1-9][0-9]?|[一二两三四五六七八九])人)?\\|([0-9]{1,7}元)?"))
            return Result.fail("偏好格式错误");
        redis.opsForValue().set(key(token,session),value,7,TimeUnit.DAYS);
        return Result.ok(true);
    }

    @DeleteMapping("/{session}")
    public Result clear(@RequestHeader("authorization") String token, @PathVariable UUID session) {
        redis.delete(key(token,session));
        return Result.ok(true);
    }
}
