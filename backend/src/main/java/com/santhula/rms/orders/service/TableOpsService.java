package com.santhula.rms.orders.service;

import com.santhula.rms.audit.service.AuditAction;
import com.santhula.rms.audit.service.AuditRecord;
import com.santhula.rms.auth.service.TerminalService;
import com.santhula.rms.common.error.ApiException;
import com.santhula.rms.common.numbering.NumberCounterService;
import com.santhula.rms.common.security.CurrentActor;
import com.santhula.rms.floor.service.FloorService;
import com.santhula.rms.orders.domain.CustomerOrder;
import com.santhula.rms.orders.domain.LineStatus;
import com.santhula.rms.orders.domain.OrderAction;
import com.santhula.rms.orders.domain.OrderLine;
import com.santhula.rms.orders.domain.OrderStateMachine;
import com.santhula.rms.orders.domain.OrderStatus;
import com.santhula.rms.orders.domain.OrderStatusHistory;
import com.santhula.rms.orders.domain.OrderType;
import com.santhula.rms.orders.domain.ServiceMode;
import com.santhula.rms.shifts.service.BusinessDayService.BusinessDayInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Move, merge and split of dine-in orders (P1-DIN-05, §3.12). All three need ORDER_TABLE_OPS (checked from the
 * contract), are audit-logged with before / after, and keep KOT history with the order the KOTs were sent from.
 */
@Service
public class TableOpsService {

    public record SplitResult(OrderView source, OrderView created) {
    }

    private final OrderContext ctx;
    private final NumberCounterService numbers;

    public TableOpsService(OrderContext ctx, NumberCounterService numbers) {
        this.ctx = ctx;
        this.numbers = numbers;
    }

    /** To a FREE table (409 TABLE_OCCUPIED otherwise). */
    @Transactional
    public OrderView move(UUID orderId, UUID tableId, int version) {
        CustomerOrder order = ctx.lockForChange(orderId, version);
        List<OrderLine> lines = ctx.linesOf(order);
        OrderContext.require(OrderAction.MOVE_TABLE, order, lines);
        UUID from = order.getDineIn().getTableId();
        if (from.equals(tableId)) {
            throw ApiException.validation("tableId", "The order is already on this table");
        }
        FloorService.TableInfo target = ctx.lockFreeTable(tableId, "tableId");
        String fromNumber = ctx.floor.tableInfo(from).map(FloorService.TableInfo::number).orElse("?");
        var before = OrderContext.snapshot(order, lines);
        order.moveToTable(tableId);
        OrderView view = ctx.save(order, lines);
        ctx.audit.record(AuditRecord.of(AuditAction.UPDATE, "ORDER", order.getId()).before(before)
                .after(OrderContext.snapshot(order, lines))
                .reason("Moved from table " + fromNumber + " to table " + target.number()).build());
        ctx.tableChanged(from, order.getId());
        ctx.tableChanged(tableId, order.getId());
        return view;
    }

    /**
     * Every non-cancelled line of the source goes to the target; the source becomes MERGED and frees its table. KOTs
     * stay with the source. Both must be editable dine-in orders of the same type and price list.
     */
    @Transactional
    public OrderView merge(UUID sourceId, UUID targetId, int sourceVersion, int targetVersion) {
        if (sourceId.equals(targetId)) {
            throw ApiException.validation("targetOrderId", "Choose another order to merge into");
        }
        // Lock both rows in a fixed order, so two merges in opposite directions cannot deadlock.
        CustomerOrder source;
        CustomerOrder target;
        if (sourceId.compareTo(targetId) < 0) {
            source = ctx.lockForChange(sourceId, sourceVersion);
            target = ctx.lockForChange(targetId, targetVersion);
        } else {
            target = ctx.lockForChange(targetId, targetVersion);
            source = ctx.lockForChange(sourceId, sourceVersion);
        }
        List<OrderLine> sourceLines = ctx.linesOf(source);
        List<OrderLine> targetLines = new ArrayList<>(ctx.linesOf(target));
        OrderContext.require(OrderAction.MERGE, source, sourceLines);
        if (target.mode() != ServiceMode.DINE_IN
                || !OrderStateMachine.legal(OrderContext.state(target, targetLines)).contains(OrderAction.MERGE)) {
            throw ApiException.conflict("ILLEGAL_STATUS_TRANSITION", "Not allowed now",
                    "Order " + target.getOrderNo() + " cannot take merged items now. Choose an open dine-in order.");
        }
        if (source.getOrderType() != target.getOrderType() || !Objects.equals(source.getCustomerId(), target.getCustomerId())
                && source.getOrderType() == OrderType.CREDIT) {
            throw ApiException.conflict("ILLEGAL_STATUS_TRANSITION", "Not allowed now",
                    "Only orders of the same kind (and, for credit, the same customer) can be merged.");
        }
        if (source.getPriceList() != target.getPriceList()) {
            throw ApiException.conflict("PRICE_LIST_MISMATCH", "Different price lists",
                    "Order " + source.getOrderNo() + " uses " + source.getPriceList() + " prices and order " + target.getOrderNo()
                            + " uses " + target.getPriceList() + ". Change one first.");
        }

        var sourceBefore = OrderContext.snapshot(source, sourceLines);
        var targetBefore = OrderContext.snapshot(target, targetLines);
        int nextNo = ctx.lines.maxLineNo(target.getId());
        List<OrderLine> moved = sourceLines.stream().filter(OrderLine::counts).toList();
        List<OrderLine> stay = sourceLines.stream().filter(l -> !l.counts()).toList();
        for (OrderLine l : moved) {
            l.moveTo(target.getId(), ++nextNo);
            targetLines.add(l);
        }
        if (target.getStatus() == OrderStatus.OPEN && moved.stream().anyMatch(l -> l.getStatus() == LineStatus.SENT)) {
            ctx.changeStatus(target, OrderStatus.SENT_TO_KITCHEN);   // it now has items in the kitchen
        }
        UUID sourceTable = source.getDineIn().getTableId();
        ctx.changeStatus(source, OrderStatus.MERGED);
        source.markMerged(target.getId(), ctx.now());

        ctx.save(source, stay);
        OrderView view = ctx.save(target, targetLines);
        ctx.audit.record(AuditRecord.of(AuditAction.UPDATE, "ORDER", source.getId()).before(sourceBefore)
                .after(OrderContext.snapshot(source, stay)).reason("Merged into order " + target.getOrderNo()).build());
        ctx.audit.record(AuditRecord.of(AuditAction.UPDATE, "ORDER", target.getId()).before(targetBefore)
                .after(OrderContext.snapshot(target, targetLines)).reason("Order " + source.getOrderNo() + " merged in").build());
        ctx.tableChanged(sourceTable, source.getId());
        return view;
    }

    /**
     * The chosen PENDING or SENT lines go to a new dine-in order on the same table or a FREE one (Q-M12-5). At least
     * one line must stay. KOT history stays with this order.
     */
    @Transactional
    public SplitResult split(UUID orderId, List<UUID> lineIds, UUID tableId, int guests, int version) {
        CustomerOrder source = ctx.lockForChange(orderId, version);
        List<OrderLine> sourceLines = ctx.linesOf(source);
        OrderContext.require(OrderAction.SPLIT, source, sourceLines);
        Set<UUID> chosen = Set.copyOf(lineIds);
        List<OrderLine> moved = sourceLines.stream().filter(l -> chosen.contains(l.getId())).toList();
        if (moved.size() != chosen.size() || moved.stream().anyMatch(l -> !l.counts())) {
            throw ApiException.validation("lineIds", "Choose items of this order that are not cancelled");
        }
        if (sourceLines.stream().filter(OrderLine::counts).count() == moved.size()) {
            throw ApiException.validation("lineIds", "At least one item must stay on this order");
        }
        UUID sourceTable = source.getDineIn().getTableId();
        if (sourceTable.equals(tableId)) {
            ctx.floor.lockTable(tableId);   // a split may share the table (§3.12)
        } else {
            ctx.lockFreeTable(tableId, "tableId");
        }

        CurrentActor actor = CurrentActor.require();
        TerminalService.TerminalInfo terminal = ctx.terminals.info(actor.terminalId())
                .orElseThrow(() -> new IllegalStateException("Terminal " + actor.terminalId() + " of the session does not exist"));
        BusinessDayInfo day = ctx.businessDays.currentOpenDay();
        CustomerOrder created = source.splitOff(day.id(), numbers.nextOrderNo(day.businessDate()), terminal.id(),
                ctx.orderingPointFor(terminal), tableId, guests);
        ctx.orders.saveAndFlush(created);
        ctx.history.save(new OrderStatusHistory(ctx.properties.branchId(), created.getId(), null, created.getStatus(), ctx.now(),
                actor.userId(), actor.terminalId()));

        var sourceBefore = OrderContext.snapshot(source, sourceLines);
        int no = 0;
        for (OrderLine l : moved) {
            l.moveTo(created.getId(), ++no);
        }
        if (moved.stream().anyMatch(l -> l.getStatus() == LineStatus.SENT)) {
            ctx.changeStatus(created, OrderStatus.SENT_TO_KITCHEN);
        }
        List<OrderLine> stay = sourceLines.stream().filter(l -> !chosen.contains(l.getId())).toList();
        OrderView createdView = ctx.save(created, new ArrayList<>(moved));
        OrderView sourceView = ctx.save(source, stay);
        ctx.audit.record(AuditRecord.of(AuditAction.UPDATE, "ORDER", source.getId()).before(sourceBefore)
                .after(OrderContext.snapshot(source, stay)).reason("Split into order " + created.getOrderNo()).build());
        ctx.audit.record(AuditRecord.of(AuditAction.CREATE, "ORDER", created.getId())
                .after(OrderContext.snapshot(created, moved)).reason("Split from order " + source.getOrderNo()).build());
        ctx.tableChanged(tableId, created.getId());
        return new SplitResult(sourceView, createdView);
    }
}
