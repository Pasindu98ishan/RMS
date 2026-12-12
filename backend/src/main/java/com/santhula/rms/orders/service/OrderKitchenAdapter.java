package com.santhula.rms.orders.service;

import com.santhula.rms.customers.service.CustomerService;
import com.santhula.rms.floor.service.FloorService;
import com.santhula.rms.floor.service.OrderingPointService;
import com.santhula.rms.kitchen.service.KitchenOrderPort;
import com.santhula.rms.orders.domain.CustomerOrder;
import com.santhula.rms.orders.domain.OrderLine;
import com.santhula.rms.orders.domain.OrderLineModifier;
import com.santhula.rms.orders.repo.CustomerOrderRepository;
import com.santhula.rms.orders.repo.OrderLineRepository;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * What the kitchen module reads about orders for its tickets (port {@link KitchenOrderPort}): order number, type, table,
 * customer, ordering point and the line texts. Read when the ticket is read, never stored on the KOT (m1.3-scope.md 3.6).
 */
@Component
public class OrderKitchenAdapter implements KitchenOrderPort {

    private final CustomerOrderRepository orders;
    private final OrderLineRepository lines;
    private final FloorService floor;
    private final CustomerService customers;
    private final OrderingPointService orderingPoints;

    public OrderKitchenAdapter(CustomerOrderRepository orders, OrderLineRepository lines, FloorService floor, CustomerService customers,
                               OrderingPointService orderingPoints) {
        this.orders = orders;
        this.lines = lines;
        this.floor = floor;
        this.customers = customers;
        this.orderingPoints = orderingPoints;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, OrderBrief> orders(Collection<UUID> orderIds) {
        if (orderIds.isEmpty()) {
            return Map.of();
        }
        List<CustomerOrder> list = orders.findAllWithParts(orderIds);
        Set<UUID> tableIds = new HashSet<>();
        Set<UUID> pointIds = new HashSet<>();
        list.forEach(o -> {
            if (o.getDineIn() != null) {
                tableIds.add(o.getDineIn().getTableId());
            }
            if (o.getOrderingPointId() != null) {
                pointIds.add(o.getOrderingPointId());
            }
        });
        Map<UUID, String> tables = floor.numbers(tableIds);
        Map<UUID, String> points = orderingPoints.names(pointIds);
        Map<UUID, String> customerNames = new HashMap<>();
        Map<UUID, OrderBrief> result = new HashMap<>();
        for (CustomerOrder o : list) {
            String customer = o.getCustomerId() == null ? null
                    : customerNames.computeIfAbsent(o.getCustomerId(), id -> customers.info(id).map(CustomerService.CustomerInfo::name).orElse(null));
            String takeawayName = o.getTakeaway() == null ? null : o.getTakeaway().getTakeawayName();
            result.put(o.getId(), new OrderBrief(o.getId(), o.getOrderNo(), o.getOrderType().name(),
                    o.getServiceMode() == null ? null : o.getServiceMode().name(),
                    o.getDineIn() == null ? null : tables.get(o.getDineIn().getTableId()),
                    customer != null ? customer : takeawayName,
                    o.getTakeaway() == null ? null : o.getTakeaway().getTokenNo(),
                    o.getOrderingPointId() == null ? null : points.get(o.getOrderingPointId()), o.getStatus().name()));
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, LineBrief> lines(Collection<UUID> lineIds) {
        if (lineIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, LineBrief> result = new HashMap<>();
        for (OrderLine l : lines.findAllById(lineIds)) {
            List<String> modifiers = l.getModifiers().stream()
                    .sorted(Comparator.comparing((OrderLineModifier m) -> m.getNameSnapshot().toLowerCase(Locale.ROOT)))
                    .map(OrderLineModifier::getNameSnapshot).toList();
            result.put(l.getId(), new LineBrief(l.getId(), l.isCustom() ? l.getDescription() : l.getNameSnapshot(), modifiers, l.getNote()));
        }
        return result;
    }
}
