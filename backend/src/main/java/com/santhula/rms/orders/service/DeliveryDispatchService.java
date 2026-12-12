package com.santhula.rms.orders.service;

import com.santhula.rms.audit.service.AuditAction;
import com.santhula.rms.audit.service.AuditRecord;
import com.santhula.rms.common.error.ApiException;
import com.santhula.rms.orders.domain.CustomerOrder;
import com.santhula.rms.orders.domain.OrderAction;
import com.santhula.rms.orders.domain.OrderLine;
import com.santhula.rms.orders.domain.OrderStatus;
import com.santhula.rms.riders.service.RiderService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Delivery dispatch (P1-DEL-02/03, §3.7). A rider can be assigned while the food is cooking; the order becomes
 * ASSIGNED only once it is READY (M1.3 sets READY from the kitchen screen). Picked up needs READY or ASSIGNED with a
 * rider; delivered needs PICKED_UP. Cash settlement is M1.4.
 */
@Service
public class DeliveryDispatchService {

    private final OrderContext ctx;

    public DeliveryDispatchService(OrderContext ctx) {
        this.ctx = ctx;
    }

    @Transactional
    public OrderView assignRider(UUID orderId, UUID riderId, int version) {
        CustomerOrder order = ctx.lockForChange(orderId, version);
        List<OrderLine> lines = ctx.linesOf(order);
        OrderContext.require(OrderAction.ASSIGN_RIDER, order, lines);
        RiderService.RiderInfo rider = ctx.riders.info(riderId)
                .orElseThrow(() -> ApiException.validation("riderId", "This rider does not exist"));
        if (!rider.active()) {
            throw ApiException.validation("riderId", rider.name() + " is not on the active rider list");
        }
        UUID previous = order.getDelivery().getRiderId();
        order.assignRider(rider.id());
        if (order.getStatus() == OrderStatus.READY) {
            ctx.changeStatus(order, OrderStatus.ASSIGNED);
        }
        OrderView view = ctx.save(order, lines);
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("riderId", previous == null ? null : previous.toString());
        ctx.audit.record(AuditRecord.of(AuditAction.UPDATE, "ORDER", order.getId()).before(before)
                .after(Map.of("riderId", rider.id().toString(), "riderName", rider.name(), "status", order.getStatus().name()))
                .reason("Rider assigned").build());
        return view;
    }

    @Transactional
    public OrderView markPickedUp(UUID orderId, int version) {
        return move(orderId, version, OrderAction.MARK_PICKED_UP, OrderStatus.PICKED_UP);
    }

    @Transactional
    public OrderView markDelivered(UUID orderId, int version) {
        return move(orderId, version, OrderAction.MARK_DELIVERED, OrderStatus.DELIVERED);
    }

    private OrderView move(UUID orderId, int version, OrderAction action, OrderStatus to) {
        CustomerOrder order = ctx.lockForChange(orderId, version);
        List<OrderLine> lines = ctx.linesOf(order);
        if (action == OrderAction.MARK_PICKED_UP && order.getDelivery() != null && order.getDelivery().getRiderId() == null
                && (order.getStatus() == OrderStatus.READY || order.getStatus() == OrderStatus.ASSIGNED)) {
            throw ApiException.conflict("ILLEGAL_STATUS_TRANSITION", "No rider", "Assign a rider before the order is picked up.");
        }
        OrderContext.require(action, order, lines);
        ctx.changeStatus(order, to);
        return ctx.save(order, lines);
    }
}
