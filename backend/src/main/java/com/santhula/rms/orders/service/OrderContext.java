package com.santhula.rms.orders.service;

import com.santhula.rms.audit.service.AuditService;
import com.santhula.rms.auth.service.TerminalService;
import com.santhula.rms.auth.service.UserService;
import com.santhula.rms.common.config.RmsProperties;
import com.santhula.rms.common.error.ApiException;
import com.santhula.rms.common.security.CurrentActor;
import com.santhula.rms.customers.service.CustomerService;
import com.santhula.rms.floor.service.FloorService;
import com.santhula.rms.floor.service.OrderingPointService;
import com.santhula.rms.kitchen.service.KotService;
import com.santhula.rms.orders.domain.CustomerOrder;
import com.santhula.rms.orders.domain.LineStatus;
import com.santhula.rms.orders.domain.OrderAction;
import com.santhula.rms.orders.domain.OrderKitchenStatus;
import com.santhula.rms.orders.domain.OrderLine;
import com.santhula.rms.orders.domain.OrderStateMachine;
import com.santhula.rms.orders.domain.OrderStatus;
import com.santhula.rms.orders.domain.OrderStatusHistory;
import com.santhula.rms.orders.domain.TableStatus;
import com.santhula.rms.orders.repo.CustomerOrderRepository;
import com.santhula.rms.orders.repo.OrderLineRepository;
import com.santhula.rms.orders.repo.OrderStatusHistoryRepository;
import com.santhula.rms.riders.service.RiderService;
import com.santhula.rms.settings.service.DeliveryAreaService;
import com.santhula.rms.shifts.service.BusinessDayService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * What every order operation shares (package-private helper of the order services): loading and locking an order
 * with the version check, its lines, the state machine guard, status history, saving with a version bump and the
 * ORDER_CHANGED event, and the response view.
 */
@Component
class OrderContext {

    final CustomerOrderRepository orders;
    final OrderLineRepository lines;
    final OrderStatusHistoryRepository history;
    final BusinessDayService businessDays;
    final FloorService floor;
    final OrderingPointService orderingPoints;
    final DeliveryAreaService deliveryAreas;
    final CustomerService customers;
    final TerminalService terminals;
    final UserService users;
    final RiderService riders;
    final KotService kots;
    final OrderEventPublisher events;
    final AuditService audit;
    final RmsProperties properties;
    final Clock clock;

    @SuppressWarnings("java:S107")
    OrderContext(CustomerOrderRepository orders, OrderLineRepository lines, OrderStatusHistoryRepository history,
                 BusinessDayService businessDays, FloorService floor, OrderingPointService orderingPoints,
                 DeliveryAreaService deliveryAreas, CustomerService customers, TerminalService terminals, UserService users,
                 RiderService riders, KotService kots, OrderEventPublisher events, AuditService audit, RmsProperties properties,
                 Clock clock) {
        this.orders = orders;
        this.lines = lines;
        this.history = history;
        this.businessDays = businessDays;
        this.floor = floor;
        this.orderingPoints = orderingPoints;
        this.deliveryAreas = deliveryAreas;
        this.customers = customers;
        this.terminals = terminals;
        this.users = users;
        this.riders = riders;
        this.kots = kots;
        this.events = events;
        this.audit = audit;
        this.properties = properties;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ load

    CustomerOrder find(UUID id) {
        return orders.findWithParts(id).orElseThrow(() -> ApiException.notFound("This order"));
    }

    /**
     * Locks the order row for this transaction (one change of an order at a time), then checks the version the
     * client last saw: 409 VERSION_CONFLICT when someone changed it meanwhile (§3.15).
     */
    CustomerOrder lockForChange(UUID id, Integer expectedVersion) {
        CustomerOrder order = orders.findByIdForUpdate(id).orElseThrow(() -> ApiException.notFound("This order"));
        if (expectedVersion == null || !expectedVersion.equals(order.getVersion())) {
            throw ApiException.versionConflict("order");
        }
        return order;
    }

    List<OrderLine> linesOf(CustomerOrder order) {
        return lines.findByOrderIdOrderByLineNo(order.getId());
    }

    // ------------------------------------------------------------------ state machine

    static OrderStateMachine.State state(CustomerOrder order, List<OrderLine> orderLines) {
        int pending = 0;
        int active = 0;
        boolean anySent = false;
        for (OrderLine l : orderLines) {
            if (l.getStatus() == LineStatus.PENDING) {
                pending++;
            }
            if (l.counts()) {
                active++;
            }
            if (l.getStatus() == LineStatus.SENT) {
                anySent = true;
            }
        }
        return OrderStateMachine.State.of(order, pending, active, anySent);
    }

    static void require(OrderAction action, CustomerOrder order, List<OrderLine> orderLines) {
        OrderStateMachine.require(action, state(order, orderLines));
    }

    // ------------------------------------------------------------------ change

    Instant now() {
        return Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    /** Status change with its history row (no row when the status stays the same). */
    void changeStatus(CustomerOrder order, OrderStatus newStatus) {
        OrderStatus old = order.getStatus();
        if (old == newStatus) {
            return;
        }
        order.changeStatus(newStatus);
        CurrentActor actor = CurrentActor.require();
        history.save(new OrderStatusHistory(properties.branchId(), order.getId(), old, newStatus, now(), actor.userId(),
                actor.terminalId()));
    }

    void recalculate(CustomerOrder order, List<OrderLine> orderLines) {
        order.recalculate(orderLines.stream().filter(OrderLine::counts).map(OrderLine::getLineAmount).toList());
    }

    /** Saves the order and its lines, bumps the order's version, queues ORDER_CHANGED and returns the fresh view. */
    OrderView save(CustomerOrder order, List<OrderLine> orderLines) {
        recalculate(order, orderLines);
        order.markChanged();
        lines.saveAll(orderLines);
        orders.saveAndFlush(order);
        lines.flush();
        events.orderChanged(order);
        return view(order);
    }

    // ------------------------------------------------------------------ tables

    /** Derived status of a table now (§3.12): FREE or OCCUPIED (BILL_PRINTED comes with bills in M1.4). */
    TableStatus tableStatus(UUID tableId) {
        return orders.tableHasOpenOrder(tableId) ? TableStatus.OCCUPIED : TableStatus.FREE;
    }

    /**
     * Locks the table row, then checks that no open order is on it, so two terminals cannot open the same table at
     * once (§3.12). The lock is held until this transaction ends.
     */
    FloorService.TableInfo lockFreeTable(UUID tableId, String field) {
        FloorService.TableInfo table = floor.lockTable(tableId)
                .orElseThrow(() -> ApiException.validation(field, "This table does not exist"));
        if (!table.active()) {
            throw ApiException.validation(field, "Table " + table.number() + " is not in use");
        }
        if (orders.tableHasOpenOrder(tableId)) {
            throw ApiException.conflict("TABLE_OCCUPIED", "Table occupied",
                    "Table " + table.number() + " already has an open order. Open that order, or choose a free table.");
        }
        return table;
    }

    /**
     * The ordering point an order from this terminal belongs to (P1-FLOOR-02). The terminal's own when it has one;
     * otherwise the default of its type: CASHIER_POS -> "Cashier", RECEPTION_POS -> "Reception". Null only for
     * terminals that cannot create orders anyway (ADMIN, KITCHEN, DISPLAY).
     */
    UUID orderingPointFor(TerminalService.TerminalInfo terminal) {
        if (terminal.orderingPointId() != null) {
            return terminal.orderingPointId();
        }
        String name = switch (terminal.type()) {
            case CASHIER_POS -> "Cashier";
            case RECEPTION_POS -> "Reception";
            default -> null;
        };
        return name == null ? null : orderingPoints.findByName(name).map(OrderingPointService.OrderingPointInfo::id).orElse(null);
    }

    void tableChanged(UUID tableId, UUID orderId) {
        orders.flush();
        events.tableStatusChanged(tableId, tableStatus(tableId), orderId);
    }

    // ------------------------------------------------------------------ view

    OrderView view(CustomerOrder order) {
        List<OrderLine> orderLines = linesOf(order);
        LocalDate businessDate = businessDays.dates(List.of(order.getBusinessDayId())).get(order.getBusinessDayId());
        String terminalName = terminals.info(order.getTerminalId()).map(TerminalService.TerminalInfo::name).orElse(null);
        CustomerService.CustomerInfo customer = order.getCustomerId() == null ? null : customers.info(order.getCustomerId()).orElse(null);
        String tableNumber = order.getDineIn() == null ? null
                : floor.tableInfo(order.getDineIn().getTableId()).map(FloorService.TableInfo::number).orElse(null);
        String areaName = order.getDelivery() == null ? null
                : deliveryAreas.areaInfo(order.getDelivery().getDeliveryAreaId()).map(DeliveryAreaService.AreaInfo::name).orElse(null);
        OrderingPointService.OrderingPointInfo point = order.getOrderingPointId() == null ? null
                : orderingPoints.find(order.getOrderingPointId()).orElse(null);
        UserService.UserInfo createdBy = order.getCreatedBy() == null ? null : users.info(order.getCreatedBy()).orElse(null);
        RiderService.RiderInfo rider = order.getDelivery() == null || order.getDelivery().getRiderId() == null ? null
                : riders.info(order.getDelivery().getRiderId()).orElse(null);

        List<KotService.KotInfo> orderKots = kots.kotsOf(List.of(order.getId()));
        Map<UUID, OrderLine> kotLines = new HashMap<>();
        orderLines.forEach(l -> kotLines.put(l.getId(), l));
        Set<UUID> missing = new HashSet<>();
        orderKots.forEach(k -> k.lines().forEach(kl -> {
            if (!kotLines.containsKey(kl.orderLineId())) {
                missing.add(kl.orderLineId());
            }
        }));
        if (!missing.isEmpty()) {
            lines.findAllById(missing).forEach(l -> kotLines.put(l.getId(), l));
        }
        return new OrderView(order, businessDate, terminalName, point, tableNumber, areaName, customer, createdBy,
                OrderStateMachine.allowed(state(order, orderLines), CurrentActor::hasPermission),
                orderLines, orderKots, kotLines, rider, OrderKitchenStatus.kitchenReady(order.mode(), order.getStatus(),
                        hasSentCounterLines(orderLines), orderKots.stream().map(KotService.KotInfo::status).toList()));
    }

    /** Whether the order has counter lines that were sent (CR-3); cancelled lines are not counted. */
    static boolean hasSentCounterLines(List<OrderLine> orderLines) {
        return orderLines.stream().anyMatch(l -> l.isCounterItem() && l.getStatus() == com.santhula.rms.orders.domain.LineStatus.SENT);
    }

    /** Sum of the counted line amounts of several orders (merge / split keep it, §9). */
    static BigDecimal amount(Collection<OrderLine> orderLines) {
        return orderLines.stream().filter(OrderLine::counts).map(OrderLine::getLineAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    static Map<String, Object> snapshot(CustomerOrder o, List<OrderLine> orderLines) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("orderNo", o.getOrderNo());
        m.put("status", o.getStatus().name());
        m.put("priceList", o.getPriceList().name());
        if (o.getDineIn() != null) {
            m.put("tableId", o.getDineIn().getTableId().toString());
            m.put("guests", o.getDineIn().getGuests());
            m.put("waiterName", o.getDineIn().getWaiterName());
        }
        if (o.getTakeaway() != null) {
            m.put("takeawayName", o.getTakeaway().getTakeawayName());
            m.put("tokenNo", o.getTakeaway().getTokenNo());
        }
        if (o.getDelivery() != null) {
            m.put("address", o.getDelivery().getAddress());
            m.put("deliveryAreaId", o.getDelivery().getDeliveryAreaId().toString());
            m.put("deliveryFee", o.getDelivery().getDeliveryFee().toPlainString());
            m.put("riderId", o.getDelivery().getRiderId() == null ? null : o.getDelivery().getRiderId().toString());
        }
        m.put("customerId", o.getCustomerId() == null ? null : o.getCustomerId().toString());
        m.put("lines", orderLines.stream().filter(OrderLine::counts)
                .map(l -> l.getLineNo() + " " + l.getNameSnapshot() + " x" + l.getQty().stripTrailingZeros().toPlainString()
                        + " = " + l.getLineAmount().toPlainString() + " (" + l.getStatus().name() + ")").toList());
        m.put("total", o.getTotal().toPlainString());
        return m;
    }
}
