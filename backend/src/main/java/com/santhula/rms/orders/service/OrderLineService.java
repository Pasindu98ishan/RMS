package com.santhula.rms.orders.service;

import com.santhula.rms.audit.service.AuditAction;
import com.santhula.rms.audit.service.AuditRecord;
import com.santhula.rms.common.domain.PriceList;
import com.santhula.rms.common.error.ApiException;
import com.santhula.rms.common.error.ApiException.FieldViolation;
import com.santhula.rms.common.security.CurrentActor;
import com.santhula.rms.menu.service.KitchenStationService;
import com.santhula.rms.menu.service.MenuItemService;
import com.santhula.rms.menu.service.MenuItemService.GroupRule;
import com.santhula.rms.menu.service.MenuItemService.OptionInfo;
import com.santhula.rms.menu.service.MenuItemService.OrderItemInfo;
import com.santhula.rms.orders.domain.CustomerOrder;
import com.santhula.rms.orders.domain.LineStatus;
import com.santhula.rms.orders.domain.OrderAction;
import com.santhula.rms.orders.domain.OrderLine;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Order lines (P1-ORD-04/05, P1-CAN-01, §3.10): add a menu or custom item, change or remove a PENDING line. Lines
 * snapshot name, unit price (from the order's price list) and modifier deltas.
 */
@Service
public class OrderLineService {

    static final String CUSTOM_ITEM_PERMISSION = "ORDER_CUSTOM_ITEM";

    /** A custom (open) item: description, unit price, and a kitchen station or {@code counterItem} (CR-3; null = false). */
    public record CustomItem(String description, BigDecimal unitPrice, UUID kitchenStationId, Boolean counterItem) {
    }

    /** {@code menuItemId} or {@code customItem}, not both. {@code modifierOptionIds} null = none. */
    public record NewLine(UUID menuItemId, CustomItem customItem, int qty, Set<UUID> modifierOptionIds, String note, int version) {
    }

    public record LineChange(int qty, Set<UUID> modifierOptionIds, String note, int version) {
    }

    private final OrderContext ctx;
    private final MenuItemService menu;
    private final KitchenStationService stations;

    public OrderLineService(OrderContext ctx, MenuItemService menu, KitchenStationService stations) {
        this.ctx = ctx;
        this.menu = menu;
        this.stations = stations;
    }

    @Transactional
    public OrderView addLine(UUID orderId, NewLine cmd) {
        if ((cmd.menuItemId() == null) == (cmd.customItem() == null)) {
            throw ApiException.validation("menuItemId", "Choose a menu item or enter a custom item");
        }
        if (cmd.customItem() != null && !CurrentActor.hasPermission(CUSTOM_ITEM_PERMISSION)) {
            throw ApiException.forbidden("FORBIDDEN", "Not allowed", "You may not add custom items.");
        }
        CustomerOrder order = ctx.lockForChange(orderId, cmd.version());
        List<OrderLine> lines = new ArrayList<>(ctx.linesOf(order));
        OrderContext.require(OrderAction.ADD_LINE, order, lines);
        int lineNo = ctx.lines.maxLineNo(order.getId()) + 1;
        String note = trimToNull(cmd.note());

        OrderLine line;
        if (cmd.customItem() != null) {
            if (cmd.modifierOptionIds() != null && !cmd.modifierOptionIds().isEmpty()) {
                throw ApiException.validation("modifierOptionIds", "A custom item has no modifiers");
            }
            line = customLine(order, lineNo, cmd.customItem(), cmd.qty(), note);
        } else {
            OrderItemInfo item = orderableItem(cmd.menuItemId());
            line = OrderLine.menuItem(ctx.properties.branchId(), order.getId(), lineNo, item.id(), item.name(), item.stationId(),
                    cmd.qty(), price(item, order.getPriceList(), "menuItemId"), note);
            line.replace(cmd.qty(), modifiers(item, cmd.modifierOptionIds()), note);
        }
        lines.add(line);
        return ctx.save(order, lines);
    }

    @Transactional
    public OrderView updateLine(UUID orderId, UUID lineId, LineChange cmd) {
        CustomerOrder order = ctx.lockForChange(orderId, cmd.version());
        List<OrderLine> lines = ctx.linesOf(order);
        // Order level first: held (ORDER_HELD), merged or final (ILLEGAL_STATUS_TRANSITION, Q47), then the line itself.
        OrderContext.require(OrderAction.UPDATE_ORDER, order, lines);
        OrderLine line = pendingLine(lines, lineId);
        List<OrderLine.ModifierSnapshot> chosen;
        if (line.isCustom()) {
            if (cmd.modifierOptionIds() != null && !cmd.modifierOptionIds().isEmpty()) {
                throw ApiException.validation("modifierOptionIds", "A custom item has no modifiers");
            }
            chosen = List.of();
        } else {
            // Modifiers are checked against today's menu; the line's own price snapshot stays as it was.
            OrderItemInfo item = menu.forOrder(line.getMenuItemId())
                    .orElseThrow(() -> ApiException.conflict("ITEM_UNAVAILABLE", "Item not available", "This menu item no longer exists."));
            chosen = modifiers(item, cmd.modifierOptionIds());
        }
        line.replace(cmd.qty(), chosen, trimToNull(cmd.note()));
        return ctx.save(order, lines);
    }

    /** Cancels a PENDING line (P1-CAN-01): no approval, audit-logged, the line stays as CANCELLED. */
    @Transactional
    public OrderView removeLine(UUID orderId, UUID lineId, int version) {
        CustomerOrder order = ctx.lockForChange(orderId, version);
        List<OrderLine> lines = ctx.linesOf(order);
        OrderContext.require(OrderAction.UPDATE_ORDER, order, lines);
        OrderLine line = pendingLine(lines, lineId);
        CurrentActor actor = CurrentActor.require();
        line.cancel(ctx.now(), actor.userId());
        OrderView view = ctx.save(order, lines);
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("orderNo", order.getOrderNo());
        before.put("lineNo", line.getLineNo());
        before.put("name", line.getNameSnapshot());
        before.put("qty", line.getQty().stripTrailingZeros().toPlainString());
        before.put("lineAmount", line.getLineAmount().toPlainString());
        before.put("status", LineStatus.PENDING.name());
        ctx.audit.record(AuditRecord.of(AuditAction.LINE_CANCELLED, "ORDER_LINE", line.getId()).before(before)
                .after(Map.of("status", LineStatus.CANCELLED.name(), "orderTotal", order.getTotal().toPlainString()))
                .reason("Removed before it was sent to the kitchen").build());
        return view;
    }

    // ------------------------------------------------------------------ helpers (also used by the price-list change)

    /** The unit price of the item on the order's price list; 422 when a FOREIGN order's item has no foreign price. */
    static BigDecimal price(OrderItemInfo item, PriceList list, String field) {
        if (list == PriceList.FOREIGN) {
            if (item.foreignPrice() == null) {
                throw ApiException.validation(field, item.name() + " has no foreign price. Use the local price list or set a foreign price.");
            }
            return item.foreignPrice();
        }
        return item.localPrice();
    }

    private OrderItemInfo orderableItem(UUID itemId) {
        OrderItemInfo item = menu.forOrder(itemId).orElseThrow(() -> ApiException.validation("menuItemId", "This menu item does not exist"));
        if (!item.orderable()) {
            String why = !item.available() && item.active() && item.categoryActive() ? " is sold out today." : " is not on the menu now.";
            throw ApiException.conflict("ITEM_UNAVAILABLE", "Item not available", item.name() + why);
        }
        return item;
    }

    private OrderLine customLine(CustomerOrder order, int lineNo, CustomItem c, int qty, String note) {
        List<FieldViolation> errors = new ArrayList<>();
        if (c.description() == null || c.description().isBlank()) {
            errors.add(new FieldViolation("customItem.description", "Describe the custom item"));
        }
        if (c.unitPrice() == null || c.unitPrice().signum() <= 0) {
            errors.add(new FieldViolation("customItem.unitPrice", "The price must be more than 0.00"));
        }
        boolean counter = Boolean.TRUE.equals(c.counterItem());
        if (counter && c.kitchenStationId() != null) {
            errors.add(new FieldViolation("customItem.kitchenStationId", "A counter item has no kitchen station"));
        } else if (!counter && (c.kitchenStationId() == null || stations.findActive(c.kitchenStationId()).isEmpty())) {
            errors.add(new FieldViolation("customItem.kitchenStationId", "Choose an active kitchen station, or make it a counter item"));
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        return OrderLine.customItem(ctx.properties.branchId(), order.getId(), lineNo, c.description().trim(),
                counter ? null : c.kitchenStationId(), qty, c.unitPrice(), note);
    }

    /**
     * The chosen options checked against the item's active modifier groups (§3.10): every option must belong to one
     * of them, and each group's required / min / max rule must hold. 422 names the group.
     */
    static List<OrderLine.ModifierSnapshot> modifiers(OrderItemInfo item, Set<UUID> optionIds) {
        Set<UUID> chosen = optionIds == null ? Set.of() : optionIds;
        Map<UUID, OptionInfo> options = new HashMap<>();
        Map<UUID, GroupRule> groupOf = new HashMap<>();
        for (GroupRule g : item.groups()) {
            if (!g.active()) {
                continue;
            }
            for (OptionInfo o : g.options()) {
                options.put(o.id(), o);
                groupOf.put(o.id(), g);
            }
        }
        List<FieldViolation> errors = new ArrayList<>();
        for (UUID id : chosen) {
            if (!options.containsKey(id)) {
                errors.add(new FieldViolation("modifierOptionIds", "One of the chosen options does not belong to " + item.name()));
                break;
            }
        }
        for (GroupRule g : item.groups()) {
            if (!g.active()) {
                continue;
            }
            long count = chosen.stream().filter(id -> groupOf.get(id) == g).count();
            int min = Math.max(g.minSelect(), g.required() ? 1 : 0);
            if (count < min) {
                errors.add(new FieldViolation("modifierOptionIds", min == 1
                        ? "Choose an option for " + g.name() : "Choose at least " + min + " options for " + g.name()));
            } else if (count > g.maxSelect()) {
                errors.add(new FieldViolation("modifierOptionIds", "Choose at most " + g.maxSelect() + " options for " + g.name()));
            }
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        List<OrderLine.ModifierSnapshot> result = new ArrayList<>();
        for (GroupRule g : item.groups()) {
            for (OptionInfo o : g.options()) {
                if (chosen.contains(o.id()) && g.active()) {
                    result.add(new OrderLine.ModifierSnapshot(o.id(), o.name(), o.priceDelta()));
                }
            }
        }
        return result;
    }

    private static OrderLine pendingLine(List<OrderLine> lines, UUID lineId) {
        OrderLine line = lines.stream().filter(l -> l.getId().equals(lineId)).findFirst()
                .orElseThrow(() -> ApiException.notFound("This order line"));
        if (line.getStatus() != LineStatus.PENDING) {
            throw ApiException.conflict("LINE_NOT_EDITABLE", "Line cannot be changed", line.getStatus() == LineStatus.SENT
                    ? line.getNameSnapshot() + " was already sent to the kitchen. Cancelling sent items needs a manager (M1.4)."
                    : line.getNameSnapshot() + " is already cancelled.");
        }
        return line;
    }

    private static String trimToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
