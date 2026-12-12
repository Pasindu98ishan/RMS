package com.santhula.rms.orders.service;

import com.santhula.rms.audit.service.AuditAction;
import com.santhula.rms.audit.service.AuditRecord;
import com.santhula.rms.auth.service.PinApprovalService;
import com.santhula.rms.common.domain.PriceList;
import com.santhula.rms.common.error.ApiException;
import com.santhula.rms.menu.service.MenuItemService;
import com.santhula.rms.orders.domain.CustomerOrder;
import com.santhula.rms.orders.domain.LineStatus;
import com.santhula.rms.orders.domain.OrderAction;
import com.santhula.rms.orders.domain.OrderLine;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * LOCAL / FOREIGN price list of an order (P1-MENU-04, §3.11). Before any line is sent: free. After: a PIN approval by
 * a user holding ORDER_PRICE_LIST_CHANGE_SENT. Every non-cancelled menu line is re-priced from today's menu; custom
 * lines keep their typed price and modifier deltas stay. Audit-logged with before/after and the approver.
 *
 * <p>The transaction does not roll back on ApiException, so a wrong PIN stays counted; every check runs before
 * anything is changed.
 */
@Service
public class PriceListChangeService {

    static final String APPROVAL_PERMISSION = "ORDER_PRICE_LIST_CHANGE_SENT";

    public record PriceListChange(PriceList priceList, String reason, String approverUsername, String approverPin, int version) {
    }

    private final OrderContext ctx;
    private final MenuItemService menu;
    private final PinApprovalService approvals;

    public PriceListChangeService(OrderContext ctx, MenuItemService menu, PinApprovalService approvals) {
        this.ctx = ctx;
        this.menu = menu;
        this.approvals = approvals;
    }

    @Transactional(noRollbackFor = ApiException.class)
    public OrderView change(UUID orderId, PriceListChange cmd) {
        CustomerOrder order = ctx.lockForChange(orderId, cmd.version());
        List<OrderLine> lines = ctx.linesOf(order);
        OrderContext.require(OrderAction.CHANGE_PRICE_LIST, order, lines);
        if (order.getPriceList() == cmd.priceList()) {
            return ctx.view(order);   // nothing to change
        }
        boolean anySent = lines.stream().anyMatch(l -> l.getStatus() == LineStatus.SENT);
        PinApprovalService.Approver approver = anySent
                ? approvals.approve(cmd.approverUsername(), cmd.approverPin(), APPROVAL_PERMISSION)
                : null;

        // Work out every new price first (422 when an item has no foreign price), then change.
        List<OrderLine> menuLines = lines.stream().filter(l -> l.counts() && !l.isCustom()).toList();
        Set<UUID> itemIds = menuLines.stream().map(OrderLine::getMenuItemId).collect(Collectors.toSet());
        Map<UUID, MenuItemService.OrderItemInfo> items = menu.forOrder(itemIds);
        Map<UUID, BigDecimal> newPrices = new HashMap<>();
        for (OrderLine l : menuLines) {
            MenuItemService.OrderItemInfo item = items.get(l.getMenuItemId());
            if (item == null) {
                throw ApiException.conflict("ITEM_UNAVAILABLE", "Item not available", l.getNameSnapshot() + " is no longer on the menu.");
            }
            newPrices.put(l.getId(), OrderLineService.price(item, cmd.priceList(), "priceList"));
        }

        Map<String, Object> before = new LinkedHashMap<>(OrderContext.snapshot(order, lines));
        order.changePriceList(cmd.priceList());
        menuLines.forEach(l -> l.reprice(newPrices.get(l.getId())));
        OrderView view = ctx.save(order, lines);
        AuditRecord.Builder record = AuditRecord.of(AuditAction.UPDATE, "ORDER", order.getId()).before(before)
                .after(OrderContext.snapshot(order, lines))
                .reason(cmd.reason() == null || cmd.reason().isBlank() ? "Price list changed to " + cmd.priceList() : cmd.reason().trim());
        if (approver != null) {
            record.approver(approver.asAuditPerson());
        }
        ctx.audit.record(record.build());
        return view;
    }
}
