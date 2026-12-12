package com.santhula.rms.orders.service;

import com.santhula.rms.common.error.ApiException;
import com.santhula.rms.kitchen.service.KotService;
import com.santhula.rms.orders.domain.CustomerOrder;
import com.santhula.rms.orders.domain.LineStatus;
import com.santhula.rms.orders.domain.OrderAction;
import com.santhula.rms.orders.domain.OrderKitchenStatus;
import com.santhula.rms.orders.domain.OrderLine;
import com.santhula.rms.orders.domain.OrderStatus;
import com.santhula.rms.orders.domain.ServiceMode;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Send to kitchen (P1-DIN-02/03, P1-KOT-01) and "mark served" (§3.5). A send makes one KOT per station for the
 * PENDING kitchen lines only, marks every PENDING line SENT (counter lines too, CR-3: no KOT, the cashier hands them
 * over) and moves the order on with {@link OrderKitchenStatus#afterSend}.
 */
@Service
public class SendToKitchenService {

    private final OrderContext ctx;
    private final ApplicationEventPublisher appEvents;

    public SendToKitchenService(OrderContext ctx, ApplicationEventPublisher appEvents) {
        this.ctx = ctx;
        this.appEvents = appEvents;
    }

    @Transactional
    public OrderView send(UUID orderId, int version) {
        CustomerOrder order = ctx.lockForChange(orderId, version);
        List<OrderLine> lines = ctx.linesOf(order);
        List<OrderLine> pending = lines.stream().filter(l -> l.getStatus() == LineStatus.PENDING).toList();
        if (pending.isEmpty() && !order.isHeld() && order.mode() != ServiceMode.TAKEAWAY) {
            throw ApiException.conflict("ILLEGAL_STATUS_TRANSITION", "Nothing to send",
                    "There are no new items to send to the kitchen.");
        }
        OrderContext.require(OrderAction.SEND_TO_KITCHEN, order, lines);

        LocalDate businessDate = ctx.businessDays.dates(List.of(order.getBusinessDayId())).get(order.getBusinessDayId());
        List<KotService.NewKotLine> kitchenLines = pending.stream().filter(l -> !l.isCounterItem())
                .map(l -> new KotService.NewKotLine(l.getId(), l.getKitchenStationId(), l.getQty())).toList();
        List<KotService.KotInfo> kots = kitchenLines.isEmpty() ? List.of()
                : ctx.kots.createKots(order.getId(), order.getOrderNo(), order.getTakeaway() == null ? null : order.getTakeaway().getTokenNo(),
                order.getBusinessDayId(), businessDate, kitchenLines);
        pending.forEach(OrderLine::markSent);
        boolean hasRider = order.getDelivery() != null && order.getDelivery().getRiderId() != null;
        List<String> statuses = kots.isEmpty() ? ctx.kots.statusesOf(order.getId()) : List.of();   // only needed without new KOTs
        ctx.changeStatus(order, OrderKitchenStatus.afterSend(order.mode(), order.getStatus(), hasRider, !kots.isEmpty(), statuses));
        OrderView view = ctx.save(order, lines);
        appEvents.publishEvent(new OrderSent(order.getId(), order.getOrderNo(), kots.stream().map(KotService.KotInfo::id).toList()));
        return view;
    }

    @Transactional
    public OrderView markServed(UUID orderId, int version) {
        CustomerOrder order = ctx.lockForChange(orderId, version);
        List<OrderLine> lines = ctx.linesOf(order);
        OrderContext.require(OrderAction.MARK_SERVED, order, lines);
        ctx.changeStatus(order, OrderStatus.SERVED);
        return ctx.save(order, lines);
    }
}
