package com.santhula.rms.orders.domain;

import com.santhula.rms.common.domain.BaseEntity;
import com.santhula.rms.common.domain.PriceList;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The order aggregate (m1.2-scope.md). Table {@code orders}: "order" is a reserved word (§3.16). Holds what every
 * order has; the data of one kind of order is in its part ({@link OrderDineIn}, {@link OrderTakeaway},
 * {@link OrderDelivery}), chosen by {@link #mode()}. Orders are never deleted.
 */
@Entity
@Table(name = "orders")
public class CustomerOrder extends BaseEntity {

    @Column(name = "branch_id", nullable = false)
    private UUID branchId;
    @Column(name = "business_day_id", nullable = false)
    private UUID businessDayId;
    @Column(name = "order_no", nullable = false)
    private int orderNo;
    @Enumerated(EnumType.STRING)
    @Column(name = "order_type", nullable = false)
    private OrderType orderType;
    @Enumerated(EnumType.STRING)
    @Column(name = "service_mode")
    private ServiceMode serviceMode;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private OrderStatus status;
    @Enumerated(EnumType.STRING)
    @Column(name = "price_list", nullable = false)
    private PriceList priceList;
    @Column(name = "terminal_id", nullable = false)
    private UUID terminalId;
    @Column(name = "ordering_point_id")
    private UUID orderingPointId;
    @Column(name = "customer_id")
    private UUID customerId;

    @Column(name = "sc_rate", nullable = false, precision = 5, scale = 2)
    private BigDecimal scRate;
    @Column(name = "tax_rate", nullable = false, precision = 5, scale = 2)
    private BigDecimal taxRate;
    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal subtotal;
    @Column(name = "service_charge", nullable = false, precision = 12, scale = 2)
    private BigDecimal serviceCharge;
    @Column(name = "discount_total", nullable = false, precision = 12, scale = 2)
    private BigDecimal discountTotal;
    @Column(name = "tax_total", nullable = false, precision = 12, scale = 2)
    private BigDecimal taxTotal;
    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal total;

    @Column(nullable = false)
    private boolean held;
    @Column(name = "merged_into_order_id")
    private UUID mergedIntoOrderId;

    @OneToOne(mappedBy = "order", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    private OrderDineIn dineIn;
    @OneToOne(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private OrderTakeaway takeaway;
    @OneToOne(mappedBy = "order", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    private OrderDelivery delivery;

    protected CustomerOrder() {
    }

    /** A new, empty OPEN order (a cart). Rates are snapshotted now (ADR-002). */
    public CustomerOrder(UUID branchId, UUID businessDayId, int orderNo, OrderType orderType, ServiceMode serviceMode,
                         PriceList priceList, UUID terminalId, UUID orderingPointId, UUID customerId,
                         BigDecimal scRate, BigDecimal taxRate) {
        if ((orderType == OrderType.CREDIT) != (serviceMode != null)) {
            throw new IllegalArgumentException("A service mode is required on CREDIT orders and only there");
        }
        this.branchId = branchId;
        this.businessDayId = businessDayId;
        this.orderNo = orderNo;
        this.orderType = orderType;
        this.serviceMode = serviceMode;
        this.status = OrderStatus.OPEN;
        this.priceList = priceList;
        this.terminalId = terminalId;
        this.orderingPointId = orderingPointId;
        this.customerId = customerId;
        this.scRate = scRate;
        this.taxRate = taxRate;
        this.held = false;
        recalculate(List.of());
    }

    /** How the order is served: the service mode of a CREDIT order, otherwise the type itself. */
    public ServiceMode mode() {
        return orderType == OrderType.CREDIT ? serviceMode : ServiceMode.valueOf(orderType.name());
    }

    public void attachDineIn(UUID tableId, int guests, String waiterName) {
        requireMode(ServiceMode.DINE_IN);
        this.dineIn = new OrderDineIn(this, tableId, guests, waiterName);
    }

    public void attachTakeaway(String takeawayName, String tokenNo) {
        requireMode(ServiceMode.TAKEAWAY);
        this.takeaway = new OrderTakeaway(this, takeawayName, tokenNo);
    }

    public void attachDelivery(String address, UUID deliveryAreaId, BigDecimal deliveryFee) {
        requireMode(ServiceMode.DELIVERY);
        this.delivery = new OrderDelivery(this, address, deliveryAreaId, deliveryFee);
        recalculate(List.of());
    }

    /** Recomputes the stored totals from the amounts of the lines that count (ADR-002). */
    public void recalculate(List<BigDecimal> lineAmounts) {
        OrderTotalsCalculator.Totals t = OrderTotalsCalculator.calculate(lineAmounts, scRate,
                discountTotal == null ? OrderTotalsCalculator.ZERO : discountTotal, taxRate,
                delivery == null ? null : delivery.getDeliveryFee());
        this.subtotal = t.subtotal();
        this.serviceCharge = t.serviceCharge();
        this.discountTotal = t.discountTotal();
        this.taxTotal = t.taxTotal();
        this.total = t.total();
    }

    // ------------------------------------------------------------------ changes (the service checks the state machine first)

    /** Something in the aggregate changed (lines, parts): the order's version goes up on flush. */
    public void markChanged() {
        touch();
    }

    /** A status change; the service writes the status history row. */
    public void changeStatus(OrderStatus newStatus) {
        this.status = newStatus;
    }

    public void hold() {
        this.held = true;
    }

    public void recall() {
        this.held = false;
    }

    public void changePriceList(PriceList newList) {
        this.priceList = newList;
    }

    public void changeCustomer(UUID newCustomerId) {
        this.customerId = newCustomerId;
    }

    /** Merge: this order's lines went to {@code targetOrderId}; its table is freed (§3.12). */
    public void markMerged(UUID targetOrderId, Instant at) {
        this.status = OrderStatus.MERGED;
        this.mergedIntoOrderId = targetOrderId;
        if (dineIn != null) {
            dineIn.release(at);
        }
    }

    public void updateDineIn(int guests, String waiterName) {
        requireMode(ServiceMode.DINE_IN);
        dineIn.update(guests, waiterName);
    }

    public void moveToTable(UUID tableId) {
        requireMode(ServiceMode.DINE_IN);
        dineIn.moveTo(tableId);
    }

    /**
     * Sets or clears the optional takeaway name; the token never changes (CR-1). An order from before 0.6.0 without a
     * token loses its takeaway row when its name is cleared (the DB check needs a name or a token).
     */
    public void renameTakeaway(String takeawayName) {
        requireMode(ServiceMode.TAKEAWAY);
        if (takeaway == null) {
            if (takeawayName != null) {
                this.takeaway = new OrderTakeaway(this, takeawayName, null);
            }
        } else if (takeawayName == null && takeaway.getTokenNo() == null) {
            this.takeaway = null;
        } else {
            takeaway.rename(takeawayName);
        }
    }

    public void updateDelivery(String address, UUID deliveryAreaId, BigDecimal deliveryFee) {
        requireMode(ServiceMode.DELIVERY);
        delivery.update(address, deliveryAreaId, deliveryFee);
    }

    public void assignRider(UUID riderId) {
        requireMode(ServiceMode.DELIVERY);
        delivery.assignRider(riderId);
    }

    /** A new order taking split-off lines (§3.12): same type, mode, price list, customer and rates as this one. */
    public CustomerOrder splitOff(UUID businessDayId, int orderNo, UUID terminalId, UUID orderingPointId, UUID tableId, int guests) {
        CustomerOrder created = new CustomerOrder(branchId, businessDayId, orderNo, orderType, serviceMode, priceList, terminalId,
                orderingPointId, customerId, scRate, taxRate);
        created.attachDineIn(tableId, guests, dineIn == null ? null : dineIn.getWaiterName());
        return created;
    }

    private void requireMode(ServiceMode expected) {
        if (mode() != expected) {
            throw new IllegalStateException("A " + mode() + " order has no " + expected + " details");
        }
    }

    public UUID getBranchId() {
        return branchId;
    }

    public UUID getBusinessDayId() {
        return businessDayId;
    }

    public int getOrderNo() {
        return orderNo;
    }

    public OrderType getOrderType() {
        return orderType;
    }

    public ServiceMode getServiceMode() {
        return serviceMode;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public PriceList getPriceList() {
        return priceList;
    }

    public UUID getTerminalId() {
        return terminalId;
    }

    public UUID getOrderingPointId() {
        return orderingPointId;
    }

    public UUID getCustomerId() {
        return customerId;
    }

    public BigDecimal getScRate() {
        return scRate;
    }

    public BigDecimal getTaxRate() {
        return taxRate;
    }

    public BigDecimal getSubtotal() {
        return subtotal;
    }

    public BigDecimal getServiceCharge() {
        return serviceCharge;
    }

    public BigDecimal getDiscountTotal() {
        return discountTotal;
    }

    public BigDecimal getTaxTotal() {
        return taxTotal;
    }

    public BigDecimal getTotal() {
        return total;
    }

    public boolean isHeld() {
        return held;
    }

    public UUID getMergedIntoOrderId() {
        return mergedIntoOrderId;
    }

    public OrderDineIn getDineIn() {
        return dineIn;
    }

    public OrderTakeaway getTakeaway() {
        return takeaway;
    }

    public OrderDelivery getDelivery() {
        return delivery;
    }
}
