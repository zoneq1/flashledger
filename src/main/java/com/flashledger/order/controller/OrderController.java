package com.flashledger.order.controller;

import com.flashledger.common.Result;
import com.flashledger.order.dto.CreateOrderRequest;
import com.flashledger.order.dto.OrderCreateVO;
import com.flashledger.order.dto.OrderPageVO;
import com.flashledger.order.dto.OrderVO;
import com.flashledger.order.service.OrdinaryOrderService;
import com.flashledger.order.service.OrderService;
import com.flashledger.order.service.RefundService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 订单查询接口。
 */
@RestController
@RequestMapping("/api/v1/order")
public class OrderController {

    private final OrderService orderService;
    private final OrdinaryOrderService ordinaryOrderService;
    private final RefundService refundService;

    public OrderController(OrderService orderService,
                           OrdinaryOrderService ordinaryOrderService,
                           RefundService refundService) {
        this.orderService = orderService;
        this.ordinaryOrderService = ordinaryOrderService;
        this.refundService = refundService;
    }

    @PostMapping
    public Result<OrderCreateVO> create(@Valid @RequestBody CreateOrderRequest request) {
        return Result.ok(ordinaryOrderService.create(request.voucherId()));
    }

    @GetMapping("/page")
    public Result<OrderPageVO> page(@RequestParam(defaultValue = "1") int page,
                                    @RequestParam(defaultValue = "20") int size,
                                    @RequestParam(required = false) Integer status) {
        return Result.ok(orderService.page(page, size, status));
    }

    @GetMapping("/{orderId}")
    public Result<OrderVO> detail(@PathVariable Long orderId) {
        return Result.ok(orderService.detail(orderId));
    }

    @PostMapping("/{orderId}/pay")
    public Result<OrderVO> pay(@PathVariable Long orderId) {
        return Result.ok(orderService.pay(orderId));
    }

    @PostMapping("/{orderId}/cancel")
    public Result<OrderVO> cancel(@PathVariable Long orderId) {
        return Result.ok(orderService.cancel(orderId));
    }

    /**
     * 演示退款：已支付订单同步 2→6，不写退款单。
     */
    @PostMapping("/{orderId}/refund")
    public Result<OrderVO> refund(@PathVariable Long orderId) {
        return Result.ok(refundService.refund(orderId));
    }
}