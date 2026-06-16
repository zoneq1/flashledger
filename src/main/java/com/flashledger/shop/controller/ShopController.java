package com.flashledger.shop.controller;

import com.flashledger.common.Result;
import com.flashledger.shop.dto.ShopVO;
import com.flashledger.shop.service.ShopService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 店铺只读接口。
 */
@RestController
@RequestMapping("/api/v1/shop")
public class ShopController {

    private final ShopService shopService;

    public ShopController(ShopService shopService) {
        this.shopService = shopService;
    }

    @GetMapping("/list")
    public Result<List<ShopVO>> list() {
        return Result.ok(shopService.list());
    }
}