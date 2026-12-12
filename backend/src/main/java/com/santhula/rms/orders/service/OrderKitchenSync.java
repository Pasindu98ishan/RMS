package com.santhula.rms.orders.service;

import com.santhula.rms.common.error.ApiException;
import com.santhula.rms.customers.service.CustomerService;
import com.santhula.rms.floor.service.FloorService;
import com.santhula.rms.kitchen.service.KotService;
import com.santhula.rms.kitchen.service.KotStatusChanged;
import com.santhula.rms.orders.domain.CustomerOrder;
import com.santhula.rms.orders.domain.OrderKitchenStatus;
import com.santhula.rms.orders.domain.OrderStatus;
import com.santhula.rms.orders.repo.CustomerOrderRepository;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The order follows the kitchen (m1.3-scope.md section 1, P1-ORD-09, P1-KDS-03). Runs inside the transaction of the KOT
 * step: the order is locked, moved on by {@link OrderKitchenStatus} (with a status history row), and ORDER_READY is
 * raised after the commit when the step made the last station READY.
 */
@Component
public class OrderKitchenSync {

    private static final Logger log = LoggerFactory.getLogger(OrderKitchenSync.class);

    private final OrderContext ctx;
    private final CustomerOrderRepository orders;
    private final KotService kots;
    private final FloorService floor;
    private final CustomerService customers;

    public OrderKitchenSync(OrderContext ctx, CustomerOrderRepository orders, KotService kots, FloorService floor, CustomerService customers) {
        this.ctx = ctx;
        this.orders = orders;
        this.kots = kots;
        this.floor = floor;
        this.customers = customers;
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void onKotStatusChanged(KotStatusChanged e) {
        CustomerOrder order = orders.findByIdForUpdate(e.orderId())
                .orElseThrow(() -> ApiException.notFound("This order"));
        List<String> statuses = kots.statusesOf(order.getId());
        boolean hasRider = order.getDelivery() != null && order.getDelivery().getRiderId() != null;
        OrderStatus target = OrderKitchenStatus.target(order.mode(), order.getStatus(), hasRider, statuses, e.from(), e.undo());
        if (target != order.getStatus()) {
            log.debug("Order {} {} -> {} (KOT {} {} -> {})", order.getOrderNo(), order.getStatus(), target, e.kotId(), e.from(), e.to());
            ctx.changeStatus(order, target);
            order.markChanged();
            orders.saveAndFlush(order);
            ctx.events.orderChanged(order);
        }
        if ("READY".equals(e.to()) && !e.undo() && OrderKitchenStatus.ready(statuses)) {
            String table = order.getDineIn() == null ? null : floor.tableInfo(order.getDineIn().getTableId()).map(FloorService.TableInfo::number).orElse(null);
            String customer = order.getCustomerId() != null ? customers.info(order.getCustomerId()).map(CustomerService.CustomerInfo::name).orElse(null)
                    : order.getTakeaway() == null ? null : order.getTakeaway().getTakeawayName();
            ctx.events.orderReady(order, table, customer);
        }
    }
}
