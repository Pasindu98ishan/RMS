package com.santhula.rms.orders.service;

import com.santhula.rms.audit.service.AuditAction;
import com.santhula.rms.audit.service.AuditRecord;
import com.santhula.rms.auth.service.TerminalService;
import com.santhula.rms.common.domain.PriceList;
import com.santhula.rms.common.error.ApiException;
import com.santhula.rms.common.error.ApiException.FieldViolation;
import com.santhula.rms.common.numbering.NumberCounterService;
import com.santhula.rms.common.security.CurrentActor;
import com.santhula.rms.customers.service.CustomerService.CustomerInfo;
import com.santhula.rms.orders.domain.CustomerOrder;
import com.santhula.rms.orders.domain.OrderAction;
import com.santhula.rms.orders.domain.OrderKitchenStatus;
import com.santhula.rms.orders.domain.LineStatus;
import com.santhula.rms.orders.domain.OrderLine;
import com.santhula.rms.orders.domain.OrderStatus;
import com.santhula.rms.orders.domain.OrderStatusHistory;
import com.santhula.rms.orders.domain.OrderTotalsCalculator;
import com.santhula.rms.orders.domain.OrderType;
import com.santhula.rms.orders.domain.ServiceMode;
import com.santhula.rms.riders.service.RiderService;
import com.santhula.rms.settings.service.DeliveryAreaService.AreaInfo;
import com.santhula.rms.settings.service.SettingsService;
import com.santhula.rms.shifts.service.BusinessDayService.BusinessDayInfo;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrderServiceImpl implements OrderService {

    /** Q-M12-1: ORDER_CREATE alone allows dine-in orders; the other types also need this. */
    static final String NON_DINE_IN_PERMISSION = "ORDER_CREATE_NON_DINE_IN";

    private final OrderContext ctx;
    private final NumberCounterService numbers;
    private final SettingsService settings;

    public OrderServiceImpl(OrderContext ctx, NumberCounterService numbers, SettingsService settings) {
        this.ctx = ctx;
        this.numbers = numbers;
        this.settings = settings;
    }

    // ------------------------------------------------------------------ create

    @Override
    @Transactional
    public OrderView createOrder(NewOrder cmd) {
        CurrentActor actor = CurrentActor.require();
        if (cmd.orderType() != OrderType.DINE_IN && !CurrentActor.hasPermission(NON_DINE_IN_PERMISSION)) {
            throw ApiException.forbidden("FORBIDDEN", "Not allowed", "You can only create dine-in orders.");
        }
        ServiceMode mode = checkShape(cmd);
        CustomerInfo customer = checkCustomer(cmd.customerId(), cmd.orderType());
        if (mode == ServiceMode.DINE_IN) {
            ctx.lockFreeTable(cmd.dineIn().tableId(), "dineIn.tableId");
        }
        AreaInfo area = mode == ServiceMode.DELIVERY ? activeArea(cmd.delivery().deliveryAreaId()) : null;

        // x-terminal: REQUIRED guarantees a terminal session; the order stores the terminal's ordering point (§3.1).
        TerminalService.TerminalInfo terminal = ctx.terminals.info(actor.terminalId())
                .orElseThrow(() -> new IllegalStateException("Terminal " + actor.terminalId() + " of the session does not exist"));
        BusinessDayInfo day = ctx.businessDays.currentOpenDay();
        int orderNo = numbers.nextOrderNo(day.businessDate());

        CustomerOrder order = new CustomerOrder(ctx.properties.branchId(), day.id(), orderNo, cmd.orderType(), cmd.serviceMode(),
                cmd.priceList() == null ? PriceList.LOCAL : cmd.priceList(), terminal.id(), ctx.orderingPointFor(terminal),
                customer == null ? null : customer.id(),
                settings.serviceChargeRate(mode.name()), OrderTotalsCalculator.ZERO);   // no tax for now (client decision)
        switch (mode) {
            case DINE_IN -> order.attachDineIn(cmd.dineIn().tableId(), cmd.dineIn().guests(), trimToNull(cmd.dineIn().waiterName()));
            case TAKEAWAY -> {
                // Every takeaway order (credit served takeaway too) gets the day's next token (CR-1, client decision 10);
                // the name is optional. Taken in this transaction, so a failed create leaves no gap.
                String name = cmd.takeaway() == null ? null : trimToNull(cmd.takeaway().takeawayName());
                order.attachTakeaway(name, String.valueOf(numbers.nextTokenNo(day.businessDate())));
            }
            case DELIVERY -> order.attachDelivery(cmd.delivery().address().trim(), area.id(), area.fee());
        }
        ctx.orders.saveAndFlush(order);
        ctx.history.save(new OrderStatusHistory(ctx.properties.branchId(), order.getId(), null, order.getStatus(),
                ctx.now(), actor.userId(), actor.terminalId()));
        ctx.events.orderChanged(order);
        if (order.getDineIn() != null) {
            ctx.tableChanged(order.getDineIn().getTableId(), order.getId());
        }
        return ctx.view(order);
    }

    // ------------------------------------------------------------------ read

    /**
     * The order with everything its response needs. {@code businessDate} is the day the order belongs to (taken when
     * it was created), not today's. 404 when it does not exist.
     */
    @Override
    @Transactional(readOnly = true)
    public OrderView getOrder(UUID orderId) {
        return ctx.view(ctx.find(orderId));
    }

    @Override
    @Transactional(readOnly = true)
    public SummaryPage listOrders(OrderFilter f, int page, int size) {
        Optional<UUID> today = f.statuses() == null || f.statuses().isEmpty() ? Optional.empty()
                : Optional.of(ctx.businessDays.today().map(BusinessDayInfo::id).orElse(UUID.randomUUID()));   // no day yet: nothing
        Specification<CustomerOrder> spec = (root, query, cb) -> {
            if (query.getResultType() != Long.class && query.getResultType() != long.class) {
                // The parts are 1:1 and read for every row (table, token, rider): load them with the page, not one by one.
                root.fetch("dineIn", JoinType.LEFT);
                root.fetch("takeaway", JoinType.LEFT);
                root.fetch("delivery", JoinType.LEFT);
            }
            List<Predicate> p = new ArrayList<>();
            p.add(cb.equal(root.get("branchId"), ctx.properties.branchId()));
            if (today.isPresent()) {
                p.add(cb.equal(root.get("businessDayId"), today.get()));
                p.add(root.get("status").in(f.statuses()));
            } else {
                p.add(cb.not(root.get("status").in(OrderStatus.FINAL)));
            }
            if (f.orderType() != null) {
                p.add(cb.equal(root.get("orderType"), f.orderType()));
            }
            if (f.held() != null) {
                p.add(cb.equal(root.get("held"), f.held()));
            }
            if (f.terminalId() != null) {
                p.add(cb.equal(root.get("terminalId"), f.terminalId()));
            }
            if (f.kitchenReady() != null) {
                // Orders that can be handed over now (P1-KDS-03): from the kitchen module, a small set of live orders, plus
                // takeaway / delivery orders whose sent lines are all counter lines (CR-3).
                Set<UUID> ready = new HashSet<>(ctx.kots.allReadyOrderIds());
                ready.addAll(counterOnlyReadyIds());
                if (f.kitchenReady()) {
                    p.add(ready.isEmpty() ? cb.disjunction() : root.get("id").in(ready));
                } else if (!ready.isEmpty()) {
                    p.add(cb.not(root.get("id").in(ready)));
                }
            }
            if (f.tableId() != null) {
                Join<Object, Object> dineIn = root.join("dineIn", JoinType.INNER);
                p.add(cb.equal(dineIn.get("tableId"), f.tableId()));
            }
            return cb.and(p.toArray(Predicate[]::new));
        };
        Page<CustomerOrder> result = ctx.orders.findAll(spec, PageRequest.of(page, size,
                Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.DESC, "orderNo"))));
        List<CustomerOrder> list = result.getContent();

        Set<UUID> tableIds = new HashSet<>();
        Set<UUID> riderIds = new HashSet<>();
        Map<UUID, String> terminalNames = new HashMap<>();
        Map<UUID, String> customerNames = new HashMap<>();
        for (CustomerOrder o : list) {
            if (o.getDineIn() != null) {
                tableIds.add(o.getDineIn().getTableId());
            }
            if (o.getDelivery() != null && o.getDelivery().getRiderId() != null) {
                riderIds.add(o.getDelivery().getRiderId());
            }
            terminalNames.computeIfAbsent(o.getTerminalId(), id -> ctx.terminals.info(id).map(TerminalService.TerminalInfo::name).orElse(null));
            if (o.getCustomerId() != null) {
                customerNames.computeIfAbsent(o.getCustomerId(), id -> ctx.customers.info(id).map(CustomerInfo::name).orElse(null));
            }
        }
        Map<UUID, String> tableNumbers = ctx.floor.numbers(tableIds);
        Map<UUID, RiderService.RiderInfo> riderInfos = ctx.riders.infos(riderIds);
        Map<UUID, Integer> lineCounts = new HashMap<>();
        Set<UUID> sentCounter = new HashSet<>();
        for (OrderLine l : ctx.lines.findByOrderIdIn(list.stream().map(CustomerOrder::getId).toList())) {
            if (l.counts()) {
                lineCounts.merge(l.getOrderId(), 1, Integer::sum);
            }
            if (l.isCounterItem() && l.getStatus() == LineStatus.SENT) {
                sentCounter.add(l.getOrderId());
            }
        }

        Set<UUID> ready = new HashSet<>(ctx.kots.readyAmong(list.stream().map(CustomerOrder::getId).toList()));
        List<UUID> counterCandidates = list.stream().filter(o -> sentCounter.contains(o.getId()))
                .filter(o -> OrderKitchenStatus.counterOnlyReady(o.mode(), o.getStatus(), true, List.of())).map(CustomerOrder::getId).toList();
        if (!counterCandidates.isEmpty()) {
            Set<UUID> withKots = ctx.kots.withLiveKots(counterCandidates);
            counterCandidates.stream().filter(id -> !withKots.contains(id)).forEach(ready::add);
        }
        List<OrderSummaryView> items = list.stream().map(o -> new OrderSummaryView(o, terminalNames.get(o.getTerminalId()),
                o.getDineIn() == null ? null : tableNumbers.get(o.getDineIn().getTableId()),
                o.getCustomerId() == null ? null : customerNames.get(o.getCustomerId()),
                o.getDelivery() == null || o.getDelivery().getRiderId() == null ? null
                        : Optional.ofNullable(riderInfos.get(o.getDelivery().getRiderId())).map(RiderService.RiderInfo::name).orElse(null),
                lineCounts.getOrDefault(o.getId(), 0), ready.contains(o.getId()))).toList();
        return new SummaryPage(items, result.getNumber(), result.getSize(), result.getTotalElements());
    }

    /** Live takeaway / delivery orders with sent counter lines and no live KOT (CR-3): ready for handover with no kitchen. */
    private Set<UUID> counterOnlyReadyIds() {
        List<UUID> candidates = ctx.lines.liveOrderIdsWithSentCounterLines(ctx.properties.branchId(), OrderStatus.FINAL).stream()
                .distinct().toList();
        if (candidates.isEmpty()) {
            return Set.of();
        }
        Set<UUID> withKots = ctx.kots.withLiveKots(candidates);
        Set<UUID> result = new HashSet<>();
        for (CustomerOrder o : ctx.orders.findAllById(candidates)) {
            if (!withKots.contains(o.getId()) && OrderKitchenStatus.counterOnlyReady(o.mode(), o.getStatus(), true, List.of())) {
                result.add(o.getId());
            }
        }
        return result;
    }

    // ------------------------------------------------------------------ update header

    @Override
    @Transactional
    public OrderView updateOrder(UUID orderId, OrderUpdate cmd) {
        CustomerOrder order = ctx.lockForChange(orderId, cmd.version());
        List<OrderLine> lines = ctx.linesOf(order);
        OrderContext.require(OrderAction.UPDATE_ORDER, order, lines);
        ServiceMode mode = order.mode();

        List<FieldViolation> errors = new ArrayList<>();
        if (mode == ServiceMode.DINE_IN && cmd.dineIn() == null) {
            errors.add(new FieldViolation("dineIn", "Enter the number of guests"));
        }
        if (mode != ServiceMode.DINE_IN && cmd.dineIn() != null) {
            errors.add(new FieldViolation("dineIn", "Only dine-in orders have guests and a waiter"));
        }
        if (mode != ServiceMode.TAKEAWAY && cmd.takeaway() != null) {
            errors.add(new FieldViolation("takeaway", "Only takeaway orders have a takeaway name"));
        }
        if (mode == ServiceMode.DELIVERY && (cmd.delivery() == null || isBlank(cmd.delivery().address()))) {
            errors.add(new FieldViolation(cmd.delivery() == null ? "delivery" : "delivery.address", "Enter the delivery address"));
        }
        if (mode != ServiceMode.DELIVERY && cmd.delivery() != null) {
            errors.add(new FieldViolation("delivery", "Only delivery orders have a delivery address"));
        }
        if (cmd.customerId() == null && (order.getOrderType() == OrderType.CREDIT || mode == ServiceMode.DELIVERY)) {
            errors.add(new FieldViolation("customerId", order.getOrderType() == OrderType.CREDIT
                    ? "Choose the credit customer" : "Choose or add the customer"));
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        CustomerInfo customer = checkCustomer(cmd.customerId(), order.getOrderType());
        AreaInfo area = null;
        if (mode == ServiceMode.DELIVERY && !cmd.delivery().deliveryAreaId().equals(order.getDelivery().getDeliveryAreaId())) {
            area = activeArea(cmd.delivery().deliveryAreaId());
        }

        var before = OrderContext.snapshot(order, lines);
        order.changeCustomer(customer == null ? null : customer.id());
        switch (mode) {
            case DINE_IN -> order.updateDineIn(cmd.dineIn().guests(), trimToNull(cmd.dineIn().waiterName()));
            case TAKEAWAY -> order.renameTakeaway(cmd.takeaway() == null ? null : trimToNull(cmd.takeaway().takeawayName()));
            case DELIVERY -> order.updateDelivery(cmd.delivery().address().trim(),
                    area == null ? order.getDelivery().getDeliveryAreaId() : area.id(),
                    area == null ? order.getDelivery().getDeliveryFee() : area.fee());   // a new area re-copies its fee
        }
        OrderView view = ctx.save(order, lines);
        ctx.audit.record(AuditRecord.of(AuditAction.UPDATE, "ORDER", order.getId()).before(before)
                .after(OrderContext.snapshot(order, lines)).build());
        return view;
    }

    // ------------------------------------------------------------------ checks

    /**
     * The type, service mode and type-specific parts fit together (422 otherwise). Returns the service mode.
     */
    private static ServiceMode checkShape(NewOrder cmd) {
        List<FieldViolation> errors = new ArrayList<>();
        if (cmd.orderType() == OrderType.CREDIT && cmd.serviceMode() == null) {
            errors.add(new FieldViolation("serviceMode", "Choose how the credit order is served"));
        }
        if (cmd.orderType() != OrderType.CREDIT && cmd.serviceMode() != null) {
            errors.add(new FieldViolation("serviceMode", "Only credit orders have a service mode"));
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        ServiceMode mode = cmd.orderType() == OrderType.CREDIT ? cmd.serviceMode() : ServiceMode.valueOf(cmd.orderType().name());

        if (mode == ServiceMode.DINE_IN && cmd.dineIn() == null) {
            errors.add(new FieldViolation("dineIn", "Choose a table and the number of guests"));
        }
        if (mode != ServiceMode.DINE_IN && cmd.dineIn() != null) {
            errors.add(new FieldViolation("dineIn", "Only dine-in orders have a table"));
        }
        if (mode != ServiceMode.TAKEAWAY && cmd.takeaway() != null) {
            errors.add(new FieldViolation("takeaway", "Only takeaway orders have a takeaway name"));
        }
        if (mode == ServiceMode.DELIVERY && cmd.delivery() == null) {
            errors.add(new FieldViolation("delivery", "Enter the delivery address and area"));
        }
        if (mode == ServiceMode.DELIVERY && cmd.delivery() != null && isBlank(cmd.delivery().address())) {
            errors.add(new FieldViolation("delivery.address", "Enter the delivery address"));
        }
        if (mode != ServiceMode.DELIVERY && cmd.delivery() != null) {
            errors.add(new FieldViolation("delivery", "Only delivery orders have a delivery address"));
        }
        if (cmd.customerId() == null && (cmd.orderType() == OrderType.CREDIT || mode == ServiceMode.DELIVERY)) {
            errors.add(new FieldViolation("customerId", cmd.orderType() == OrderType.CREDIT
                    ? "Choose the credit customer" : "Choose or add the customer"));
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        return mode;
    }

    /** The customer, when one is given: it must exist, and a credit customer must not be blocked (P1-CRD-01). */
    private CustomerInfo checkCustomer(UUID customerId, OrderType type) {
        if (customerId == null) {
            return null;
        }
        CustomerInfo customer = ctx.customers.info(customerId)
                .orElseThrow(() -> ApiException.validation("customerId", "This customer does not exist"));
        if (type == OrderType.CREDIT && customer.blocked()) {
            throw ApiException.conflict("CUSTOMER_BLOCKED", "Customer blocked",
                    customer.name() + " is blocked for credit. Ask a manager, or take a different payment.");
        }
        return customer;
    }

    private AreaInfo activeArea(UUID areaId) {
        AreaInfo area = ctx.deliveryAreas.areaInfo(areaId)
                .orElseThrow(() -> ApiException.validation("delivery.deliveryAreaId", "This delivery area does not exist"));
        if (!area.active()) {
            throw ApiException.validation("delivery.deliveryAreaId", "Delivery area " + area.name() + " is not in use");
        }
        return area;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String trimToNull(String s) {
        return isBlank(s) ? null : s.trim();
    }
}
