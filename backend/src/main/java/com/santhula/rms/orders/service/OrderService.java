package com.santhula.rms.orders.service;

import com.santhula.rms.common.domain.PriceList;
import com.santhula.rms.orders.domain.CustomerOrder;
import com.santhula.rms.orders.domain.OrderStatus;
import com.santhula.rms.orders.domain.OrderType;
import com.santhula.rms.orders.domain.ServiceMode;
import java.util.List;
import java.util.UUID;

/**
 * Orders (m1.2-scope.md). Works with domain types only; the controller maps the generated DTOs (ADR-005).
 */
public interface OrderService {

    /** Dine-in part of a new order. */
    record DineInDetails(UUID tableId, int guests, String waiterName) {
    }

    /** Takeaway part of an order: the optional name. The token is assigned by the server (CR-1). */
    record TakeawayDetails(String takeawayName) {
    }

    /** Delivery part of a new order; the fee is copied from the area. */
    record DeliveryDetails(String address, UUID deliveryAreaId) {
    }

    /**
     * A new order. {@code serviceMode} only on CREDIT orders; {@code priceList} null = LOCAL. Only the part of the
     * order's mode may be given.
     */
    record NewOrder(OrderType orderType, ServiceMode serviceMode, PriceList priceList, UUID customerId,
                    DineInDetails dineIn, TakeawayDetails takeaway, DeliveryDetails delivery) {
    }

    /** Dine-in part of a header update (the table is changed by a move). */
    record DineInUpdate(int guests, String waiterName) {
    }

    /** Full replacement of the order header (m1.2 contract UpdateOrderRequest). */
    record OrderUpdate(UUID customerId, DineInUpdate dineIn, TakeawayDetails takeaway, DeliveryDetails delivery, int version) {
    }

    record OrderFilter(List<OrderStatus> statuses, OrderType orderType, Boolean held, UUID tableId, UUID terminalId, Boolean kitchenReady) {
    }

    /** One row of the order list, with the names it shows. */
    record OrderSummaryView(CustomerOrder order, String terminalName, String tableNumber, String customerName,
                            String riderName, int lineCount, boolean kitchenReady) {
    }

    record SummaryPage(List<OrderSummaryView> items, int page, int size, long total) {
    }

    /**
     * Opens an empty order (status OPEN) at the caller's terminal (P1-ORD-01, P1-ORD-06). Opens the business day
     * if needed and takes the next order number of the day.
     */
    OrderView createOrder(NewOrder order);

    /** One order with its allowed actions for the caller. 404 when it does not exist. */
    OrderView getOrder(UUID orderId);

    /** Live orders, or a business day's orders in the given statuses, newest first (P1-ORD-07). */
    SummaryPage listOrders(OrderFilter filter, int page, int size);

    /** Header fields of an editable order; audit-logged (P1-DIN-01, P1-TKW-01, P1-DEL-01, P1-CRD-01). */
    OrderView updateOrder(UUID orderId, OrderUpdate update);
}
