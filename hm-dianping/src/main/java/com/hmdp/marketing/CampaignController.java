package com.hmdp.marketing;

import com.hmdp.dto.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

@RestController
@EnableScheduling
@RequiredArgsConstructor
public class CampaignController {
    private final CampaignService campaigns;
    private final CampaignPublisher publisher;

    @GetMapping("/merchant/shops")
    public Result shops() { return campaigns.shops(); }

    @GetMapping("/merchant/campaigns")
    public Result list(@RequestParam Long shopId) { return campaigns.list(shopId); }

    @PostMapping("/merchant/campaigns")
    public Result create(@RequestBody CampaignDraft draft) { return campaigns.create(draft); }

    @GetMapping("/merchant/campaigns/{id}/stock-reviews")
    public Result reviews(@PathVariable long id) { return campaigns.stockReviews(id); }

    @PostMapping("/merchant/campaigns/{id}/stock-reviews")
    public Result recordReview(@PathVariable long id, @RequestBody java.util.Map<String,String> body) {
        return campaigns.recordStockReview(id, body.get("notes"));
    }

    @PostMapping("/merchant/campaigns/{id}/stock-unlock")
    public Result unlock(@PathVariable long id, @RequestBody java.util.Map<String,String> body) {
        return campaigns.unlockStock(id, body.get("notes"));
    }

    @PostMapping("/merchant/campaigns/{id}/state")
    public Result change(@PathVariable Long id, @RequestParam int version, @RequestParam String target) {
        Result result = campaigns.change(id,version,target);
        if (result.getSuccess()) publisher.flush();
        return result;
    }

    @GetMapping("/voucher/batch")
    public Result batch(@RequestParam List<Long> shopIds) {
        if (shopIds.isEmpty() || shopIds.size() > 50) return Result.fail("请选择 1 到 50 家店");
        return Result.ok(campaigns.batch(shopIds));
    }

    @GetMapping("/voucher/{id}/quote")
    public Result quote(@PathVariable Long id, @RequestParam long bill,
                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return campaigns.quote(id,bill,date);
    }
}
