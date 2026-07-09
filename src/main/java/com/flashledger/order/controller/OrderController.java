package com.flashledger.order.controller;

import com.flashledger.common.Result;
import com.flashledger.order.dto.CreateOrderRequest;
import com.flashledger.order.dto.OrderCreateVO;
import com.flashledger.order.dto.OrderPageVO;
import com.flashledger.order.dto.OrderVO;
import com.flashledger.order.service.OrdinaryOrderService;
import com.flashledger.order.service.OrderService;
import com.flashledger.refund.dto.RefundCreateVO;
import com.flashledger.refund.dto.RefundRequest;
import com.flashledger.refund.service.RefundService;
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
     * 申请退款：事务内写退款单、订单 2/3→5、REFUND 本地消息，退款由消费者异步执行。
     */
    @PostMapping("/{orderId}/refund")
    public Result<RefundCreateVO> refund(@PathVariable Long orderId,
                                         @Valid @RequestBody(required = false) RefundRequest request) {
        return Result.ok(refundService.refund(orderId, request == null ? null : request.reason()));
    }
}