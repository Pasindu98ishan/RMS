package com.santhula.rms.orders.domain;

import com.santhula.rms.common.domain.BaseEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.Fetch;
import org.hibernate.annotations.FetchMode;

/**
 * One order line (P1-ORD-04/05). Name, unit price and modifier deltas are snapshots taken when the line was added,
 * so later menu changes never alter it. {@code lineAmount = qty × (unitPrice + modifiersTotal)}. Only PENDING lines
 * are edited in M1.2; a removed PENDING line stays as CANCELLED (P1-CAN-01). Merge and split move a line to another
 * order (new {@code orderId} and {@code lineNo}); its KOT history stays where it was sent from.
 */
@Entity
@Table(name = "order_line")
public class OrderLine extends BaseEntity {

    public static final int NAME_LENGTH = 100;

    @Column(name = "branch_id", nullable = false)
    private UUID branchId;
    @Column(name = "order_id", nullable = false)
    private UUID orderId;
    @Column(name = "line_no", nullable = false)
    private int lineNo;
    @Column(name = "menu_item_id")
    private UUID menuItemId;
    @Column(name = "is_custom", nullable = false)
    private boolean custom;
    @Column(name = "name_snapshot", nullable = false)
    private String nameSnapshot;
    private String description;
    /** Null on a counter item (CR-3). */
    @Column(name = "kitchen_station_id")
    private UUID kitchenStationId;
    /** Snapshot when the line was added (CR-3): no KOT, handed over by the cashier. DB check: counterItem == (station null). */
    @Column(name = "counter_item", nullable = false)
    private boolean counterItem;
    @Column(nullable = false, precision = 10, scale = 3)
    private BigDecimal qty;
    @Column(name = "unit_price", nullable = false, precision = 12, scale = 2)
    private BigDecimal unitPrice;
    @Column(name = "modifiers_total", nullable = false, precision = 12, scale = 2)
    private BigDecimal modifiersTotal;
    @Column(name = "line_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal lineAmount;
    private String note;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private LineStatus status = LineStatus.PENDING;
    @Column(name = "cancelled_at")
    private Instant cancelledAt;
    @Column(name = "cancelled_by")
    private UUID cancelledBy;

    @OneToMany(mappedBy = "line", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    @Fetch(FetchMode.SUBSELECT)
    private List<OrderLineModifier> modifiers = new ArrayList<>();

    protected OrderLine() {
    }

    /** A menu item line. */
    public static OrderLine menuItem(UUID branchId, UUID orderId, int lineNo, UUID menuItemId, String name, UUID stationId,
                                     int qty, BigDecimal unitPrice, String note) {
        OrderLine l = new OrderLine(branchId, orderId, lineNo, stationId, qty, unitPrice, note);
        l.menuItemId = menuItemId;
        l.custom = false;
        l.nameSnapshot = truncate(name);
        return l;
    }

    /** A custom (open) item line (P1-ORD-05): description and a price above zero. */
    public static OrderLine customItem(UUID branchId, UUID orderId, int lineNo, String description, UUID stationId,
                                       int qty, BigDecimal unitPrice, String note) {
        OrderLine l = new OrderLine(branchId, orderId, lineNo, stationId, qty, unitPrice, note);
        l.custom = true;
        l.description = description;
        l.nameSnapshot = truncate(description);
        return l;
    }

    private OrderLine(UUID branchId, UUID orderId, int lineNo, UUID stationId, int qty, BigDecimal unitPrice, String note) {
        this.branchId = branchId;
        this.orderId = orderId;
        this.lineNo = lineNo;
        this.kitchenStationId = stationId;
        this.counterItem = stationId == null;
        this.qty = BigDecimal.valueOf(qty).setScale(3);
        this.unitPrice = unitPrice.setScale(2, RoundingMode.HALF_UP);
        this.note = note;
        this.modifiersTotal = BigDecimal.ZERO.setScale(2);
        recalculate();
    }

    /** Replaces quantity, modifiers (option id, name, delta snapshots) and note of a PENDING line. */
    public void replace(int qty, List<ModifierSnapshot> chosen, String note) {
        requirePending();
        this.qty = BigDecimal.valueOf(qty).setScale(3);
        this.note = note;
        this.modifiers.clear();
        for (ModifierSnapshot m : chosen) {
            this.modifiers.add(new OrderLineModifier(this, branchId, m.optionId(), m.name(), m.priceDelta()));
        }
        this.modifiersTotal = chosen.stream().map(ModifierSnapshot::priceDelta).reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
        recalculate();
    }

    /** New unit price after a price-list change (§3.11). Modifier deltas are unchanged. */
    public void reprice(BigDecimal unitPrice) {
        this.unitPrice = unitPrice.setScale(2, RoundingMode.HALF_UP);
        recalculate();
    }

    public void markSent() {
        requirePending();
        this.status = LineStatus.SENT;
    }

    /** Cancels a PENDING line (P1-CAN-01); the line stays on the order for history. */
    public void cancel(Instant at, UUID by) {
        requirePending();
        this.status = LineStatus.CANCELLED;
        this.cancelledAt = at;
        this.cancelledBy = by;
    }

    /** Merge / split: the line now belongs to another order. */
    public void moveTo(UUID orderId, int lineNo) {
        this.orderId = orderId;
        this.lineNo = lineNo;
    }

    public boolean counts() {
        return status != LineStatus.CANCELLED;
    }

    private void requirePending() {
        if (status != LineStatus.PENDING) {
            throw new IllegalStateException("Line " + getId() + " is " + status);
        }
    }

    private void recalculate() {
        this.lineAmount = qty.multiply(unitPrice.add(modifiersTotal)).setScale(2, RoundingMode.HALF_UP);
    }

    private static String truncate(String s) {
        return s.length() > NAME_LENGTH ? s.substring(0, NAME_LENGTH) : s;
    }

    /** A chosen modifier option with its name and delta at the time it was chosen. */
    public record ModifierSnapshot(UUID optionId, String name, BigDecimal priceDelta) {
    }

    public UUID getBranchId() {
        return branchId;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public int getLineNo() {
        return lineNo;
    }

    public UUID getMenuItemId() {
        return menuItemId;
    }

    public boolean isCustom() {
        return custom;
    }

    public String getNameSnapshot() {
        return nameSnapshot;
    }

    public String getDescription() {
        return description;
    }

    public boolean isCounterItem() {
        return counterItem;
    }

    public UUID getKitchenStationId() {
        return kitchenStationId;
    }

    public BigDecimal getQty() {
        return qty;
    }

    public BigDecimal getUnitPrice() {
        return unitPrice;
    }

    public BigDecimal getModifiersTotal() {
        return modifiersTotal;
    }

    public BigDecimal getLineAmount() {
        return lineAmount;
    }

    public String getNote() {
        return note;
    }

    public LineStatus getStatus() {
        return status;
    }

    public List<OrderLineModifier> getModifiers() {
        return modifiers;
    }
}
