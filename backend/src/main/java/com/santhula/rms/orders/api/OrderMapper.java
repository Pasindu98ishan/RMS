package com.santhula.rms.orders.api;

import com.santhula.rms.api.generated.model.AddOrderLineRequest;
import com.santhula.rms.api.generated.model.CreateOrderRequest;
import com.santhula.rms.api.generated.model.Kot;
import com.santhula.rms.api.generated.model.KotLine;
import com.santhula.rms.api.generated.model.KotStatus;
import com.santhula.rms.api.generated.model.LineStatus;
import com.santhula.rms.api.generated.model.Order;
import com.santhula.rms.api.generated.model.OrderAction;
import com.santhula.rms.api.generated.model.OrderCustomer;
import com.santhula.rms.api.generated.model.OrderDelivery;
import com.santhula.rms.api.generated.model.OrderDineIn;
import com.santhula.rms.api.generated.model.OrderLine;
import com.santhula.rms.api.generated.model.OrderLineModifier;
import com.santhula.rms.api.generated.model.OrderRider;
import com.santhula.rms.api.generated.model.OrderStatus;
import com.santhula.rms.api.generated.model.OrderSummary;
import com.santhula.rms.api.generated.model.OrderSummaryPage;
import com.santhula.rms.api.generated.model.OrderTakeaway;
import com.santhula.rms.api.generated.model.OrderType;
import com.santhula.rms.api.generated.model.OrderingPoint;
import com.santhula.rms.api.generated.model.PriceList;
import com.santhula.rms.api.generated.model.ServiceMode;
import com.santhula.rms.api.generated.model.TableOrderRef;
import com.santhula.rms.api.generated.model.TableStatus;
import com.santhula.rms.api.generated.model.TableStatusEntry;
import com.santhula.rms.api.generated.model.TerminalRef;
import com.santhula.rms.api.generated.model.UpdateOrderLineRequest;
import com.santhula.rms.api.generated.model.UpdateOrderRequest;
import com.santhula.rms.api.generated.model.UserRef;
import com.santhula.rms.kitchen.service.KotService;
import com.santhula.rms.orders.domain.CustomerOrder;
import com.santhula.rms.orders.service.OrderLineService;
import com.santhula.rms.orders.service.OrderService;
import com.santhula.rms.orders.service.OrderView;
import com.santhula.rms.orders.service.TableStatusService;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Generated DTOs ↔ order service types (ADR-005: DTOs stay in the api package). */
@org.springframework.stereotype.Component
public class OrderMapper {

    // ------------------------------------------------------------------ requests

    public OrderService.NewOrder newOrder(CreateOrderRequest req) {
        return new OrderService.NewOrder(
                com.santhula.rms.orders.domain.OrderType.valueOf(req.getOrderType().getValue()),
                req.getServiceMode() == null ? null : com.santhula.rms.orders.domain.ServiceMode.valueOf(req.getServiceMode().getValue()),
                req.getPriceList() == null ? null : com.santhula.rms.common.domain.PriceList.valueOf(req.getPriceList().getValue()),
                req.getCustomerId(),
                req.getDineIn() == null ? null
                        : new OrderService.DineInDetails(req.getDineIn().getTableId(), req.getDineIn().getGuests(), req.getDineIn().getWaiterName()),
                req.getTakeaway() == null ? null : new OrderService.TakeawayDetails(req.getTakeaway().getTakeawayName()),
                req.getDelivery() == null ? null
                        : new OrderService.DeliveryDetails(req.getDelivery().getAddress(), req.getDelivery().getDeliveryAreaId()));
    }

    public OrderService.OrderUpdate orderUpdate(UpdateOrderRequest req) {
        return new OrderService.OrderUpdate(req.getCustomerId(),
                req.getDineIn() == null ? null : new OrderService.DineInUpdate(req.getDineIn().getGuests(), req.getDineIn().getWaiterName()),
                req.getTakeaway() == null ? null : new OrderService.TakeawayDetails(req.getTakeaway().getTakeawayName()),
                req.getDelivery() == null ? null
                        : new OrderService.DeliveryDetails(req.getDelivery().getAddress(), req.getDelivery().getDeliveryAreaId()),
                req.getVersion());
    }

    public OrderLineService.NewLine newLine(AddOrderLineRequest req) {
        return new OrderLineService.NewLine(req.getMenuItemId(),
                req.getCustomItem() == null ? null : new OrderLineService.CustomItem(req.getCustomItem().getDescription(),
                        req.getCustomItem().getUnitPrice(), req.getCustomItem().getKitchenStationId(), req.getCustomItem().getCounterItem()),
                req.getQty(), req.getModifierOptionIds(), req.getNote(), req.getVersion());
    }

    public OrderLineService.LineChange lineChange(UpdateOrderLineRequest req) {
        return new OrderLineService.LineChange(req.getQty(), req.getModifierOptionIds(), req.getNote(), req.getVersion());
    }

    // ------------------------------------------------------------------ responses

    public Order order(OrderView v) {
        CustomerOrder o = v.order();
        Set<OrderAction> actions = new LinkedHashSet<>();
        v.allowedActions().forEach(a -> actions.add(OrderAction.fromValue(a.name())));

        Order dto = new Order(
                o.getId(),
                o.getOrderNo(),
                v.businessDate(),
                OrderType.fromValue(o.getOrderType().name()),
                OrderStatus.fromValue(o.getStatus().name()),
                PriceList.fromValue(o.getPriceList().name()),
                o.isHeld(),
                v.kitchenReady(),
                new TerminalRef(o.getTerminalId(), v.terminalName()),
                new ArrayList<>(v.lines().stream().map(OrderMapper::line).toList()),
                new ArrayList<>(v.kots().stream().map(k -> kot(k, v)).toList()),
                o.getSubtotal(),
                o.getScRate(),
                o.getServiceCharge(),
                o.getDiscountTotal(),
                o.getTaxRate(),
                o.getTaxTotal(),
                o.getTotal(),
                actions,
                v.createdBy() == null ? null : new UserRef(v.createdBy().id(), v.createdBy().username(), v.createdBy().fullName()),
                utc(o.getCreatedAt()),
                utc(o.getUpdatedAt()),
                o.getVersion());
        if (o.getServiceMode() != null) {
            dto.serviceMode(ServiceMode.fromValue(o.getServiceMode().name()));
        }
        if (v.orderingPoint() != null) {
            dto.orderingPoint(new OrderingPoint(v.orderingPoint().id(), v.orderingPoint().name()));
        }
        if (v.customer() != null) {
            dto.customer(new OrderCustomer(v.customer().id(), v.customer().name(), v.customer().phone(), v.customer().address())
                    .company(v.customer().company()));
        }
        if (o.getDineIn() != null) {
            dto.dineIn(new OrderDineIn(o.getDineIn().getTableId(), v.tableNumber(), o.getDineIn().getGuests())
                    .waiterName(o.getDineIn().getWaiterName()));
        }
        if (o.getTakeaway() != null) {
            dto.takeaway(new OrderTakeaway()
                    .takeawayName(o.getTakeaway().getTakeawayName())
                    .tokenNo(o.getTakeaway().getTokenNo()));
        }
        if (o.getDelivery() != null) {
            OrderDelivery delivery = new OrderDelivery(o.getDelivery().getAddress(), o.getDelivery().getDeliveryAreaId(),
                    v.deliveryAreaName(), o.getDelivery().getDeliveryFee());
            if (v.rider() != null) {
                delivery.rider(new OrderRider(v.rider().id(), v.rider().name(), v.rider().phone()));
            }
            dto.delivery(delivery);
        }
        if (o.getMergedIntoOrderId() != null) {
            dto.mergedIntoOrderId(o.getMergedIntoOrderId());
        }
        return dto;
    }

    private static OrderLine line(com.santhula.rms.orders.domain.OrderLine l) {
        OrderLine dto = new OrderLine(l.getId(), l.getLineNo(), l.isCustom(), l.isCustom() ? l.getDescription() : l.getNameSnapshot(), l.isCounterItem(),
                qty(l.getQty()), l.getUnitPrice(),
                new ArrayList<>(sortedModifiers(l).stream()
                        .map(m -> new OrderLineModifier(m.getModifierOptionId(), m.getNameSnapshot(), m.getPriceDelta())).toList()),
                l.getModifiersTotal(), l.getLineAmount(), LineStatus.fromValue(l.getStatus().name()))
                .note(l.getNote()).kitchenStationId(l.getKitchenStationId());
        if (l.getMenuItemId() != null) {
            dto.menuItemId(l.getMenuItemId());
        }
        return dto;
    }

    /** Same order whether the line was just changed or read back: by option name (the database order differs by collation). */
    private static List<com.santhula.rms.orders.domain.OrderLineModifier> sortedModifiers(com.santhula.rms.orders.domain.OrderLine l) {
        return l.getModifiers().stream().sorted(java.util.Comparator
                .comparing((com.santhula.rms.orders.domain.OrderLineModifier m) -> m.getNameSnapshot().toLowerCase(java.util.Locale.ROOT))
                .thenComparing(com.santhula.rms.orders.domain.OrderLineModifier::getModifierOptionId)).toList();
    }

    private static Kot kot(KotService.KotInfo k, OrderView v) {
        List<KotLine> lines = new ArrayList<>();
        for (KotService.KotLineInfo kl : k.lines()) {
            com.santhula.rms.orders.domain.OrderLine l = v.kotLines().get(kl.orderLineId());
            KotLine dto = new KotLine(kl.orderLineId(), l == null ? "" : l.getNameSnapshot(), qty(kl.qty()), kl.cancelled());
            if (l != null) {
                dto.note(l.getNote());
                dto.modifierNames(new ArrayList<>(sortedModifiers(l).stream().map(m -> m.getNameSnapshot()).toList()));
            }
            lines.add(dto);
        }
        return new Kot(k.id(), k.kotNo(), k.kitchenStationId(), k.kitchenStationName(), KotStatus.fromValue(k.status()),
                utc(k.sentAt()), lines).resent(k.resent());
    }

    public OrderSummaryPage summaryPage(OrderService.SummaryPage p) {
        return new OrderSummaryPage(p.page(), p.size(), p.total(), new ArrayList<>(p.items().stream().map(OrderMapper::summary).toList()));
    }

    private static OrderSummary summary(OrderService.OrderSummaryView s) {
        CustomerOrder o = s.order();
        OrderSummary dto = new OrderSummary(o.getId(), o.getOrderNo(), OrderType.fromValue(o.getOrderType().name()),
                OrderStatus.fromValue(o.getStatus().name()), PriceList.fromValue(o.getPriceList().name()), o.isHeld(), s.kitchenReady(),
                new TerminalRef(o.getTerminalId(), s.terminalName()), s.lineCount(), o.getTotal(), utc(o.getCreatedAt()),
                utc(o.getUpdatedAt()));
        if (o.getServiceMode() != null) {
            dto.serviceMode(ServiceMode.fromValue(o.getServiceMode().name()));
        }
        if (o.getDineIn() != null) {
            dto.tableId(o.getDineIn().getTableId()).tableNumber(s.tableNumber());
        }
        if (o.getTakeaway() != null) {
            dto.takeawayName(o.getTakeaway().getTakeawayName()).tokenNo(o.getTakeaway().getTokenNo());
        }
        return dto.customerName(s.customerName()).riderName(s.riderName());
    }

    public TableStatusEntry tableStatus(TableStatusService.TableStatusView t) {
        return new TableStatusEntry(t.tableId(), t.tableNumber(), TableStatus.fromValue(t.status().name()),
                new ArrayList<>(t.orders().stream().map(o -> new TableOrderRef(o.orderId(), o.orderNo(), OrderStatus.fromValue(o.status()),
                        o.guests(), o.total())).toList()));
    }

    private static Integer qty(BigDecimal qty) {
        return qty.intValue();
    }

    static OffsetDateTime utc(Instant i) {
        return i == null ? null : i.atOffset(ZoneOffset.UTC);
    }
}
