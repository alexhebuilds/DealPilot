package com.hmdp.controller;

import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.utils.UserHolder;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/favorites")
public class FavoriteController {
    private final JdbcTemplate db;

    public FavoriteController(JdbcTemplate db) {
        this.db = db;
    }

    private long currentUser() {
        UserDTO user = UserHolder.getUser();
        if (user == null || user.getId() == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return user.getId();
    }

    @GetMapping
    public Result list(@RequestParam(defaultValue = "1") int page) {
        long user = currentUser();
        if (page < 1 || page > 10000) return Result.fail("页码无效");
        return Result.ok(db.queryForList("SELECT s.id, s.name FROM tb_shop_favorite f " +
                "JOIN tb_shop s ON s.id = f.shop_id WHERE f.user_id = ? " +
                "ORDER BY f.created_at DESC, f.shop_id DESC LIMIT 10 OFFSET ?", user, (page - 1) * 10));
    }

    private boolean contains(long user, long shopId) {
        return Integer.valueOf(1).equals(db.queryForObject(
                "SELECT COUNT(*) FROM tb_shop_favorite WHERE user_id = ? AND shop_id = ?",
                Integer.class, user, shopId));
    }

    @GetMapping("/{shopId}")
    public Result status(@PathVariable long shopId) {
        return Result.ok(contains(currentUser(), shopId));
    }

    @PutMapping("/{shopId}")
    public Result add(@PathVariable long shopId) {
        long user = currentUser();
        if (shopId <= 0) return Result.fail("门店编号无效");
        int changed = db.update("INSERT INTO tb_shop_favorite (user_id, shop_id) " +
                "SELECT ?, id FROM tb_shop WHERE id = ? ON DUPLICATE KEY UPDATE shop_id = tb_shop_favorite.shop_id",
                user, shopId);
        return changed > 0 || contains(user, shopId) ? Result.ok(true) : Result.fail("门店不存在");
    }

    @DeleteMapping("/{shopId}")
    public Result remove(@PathVariable long shopId) {
        db.update("DELETE FROM tb_shop_favorite WHERE user_id = ? AND shop_id = ?", currentUser(), shopId);
        return Result.ok(false);
    }
}
