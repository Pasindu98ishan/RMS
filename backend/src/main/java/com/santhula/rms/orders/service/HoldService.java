package com.santhula.rms.orders.service;

import com.santhula.rms.orders.domain.CustomerOrder;
import com.santhula.rms.orders.domain.OrderAction;
import com.santhula.rms.orders.domain.OrderLine;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Hold and recall (P1-ORD-07, §3.13): a held order is an OPEN order with no sent lines, parked at its terminal. Held
 * orders are listed per terminal ({@code GET /orders?held=true&terminalId=}); any terminal may recall one.
 */
@Service
public class HoldService {

    private final OrderContext ctx;

    public HoldService(OrderContext ctx) {
        this.ctx = ctx;
    }

    @Transactional
    public OrderView hold(UUID orderId, int version) {
        CustomerOrder order = ctx.lockForChange(orderId, version);
        List<OrderLine> lines = ctx.linesOf(order);
        OrderContext.require(OrderAction.HOLD, order, lines);
        order.hold();
        return ctx.save(order, lines);
    }

    @Transactional
    public OrderView recall(UUID orderId, int version) {
        CustomerOrder order = ctx.lockForChange(orderId, version);
        List<OrderLine> lines = ctx.linesOf(order);
        OrderContext.require(OrderAction.RECALL, order, lines);
        order.recall();
        return ctx.save(order, lines);
    }
}
