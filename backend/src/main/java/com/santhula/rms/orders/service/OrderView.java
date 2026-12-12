package com.santhula.rms.orders.service;

import com.santhula.rms.auth.service.UserService;
import com.santhula.rms.customers.service.CustomerService;
import com.santhula.rms.floor.service.OrderingPointService;
import com.santhula.rms.kitchen.service.KotService;
import com.santhula.rms.orders.domain.CustomerOrder;
import com.santhula.rms.orders.domain.OrderAction;
import com.santhula.rms.orders.domain.OrderLine;
import com.santhula.rms.riders.service.RiderService;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * An order with what its response needs from other modules (names, the customer, who created it) and the actions
 * the caller may take on it. Read inside the service's transaction, so the mapper never loads anything.
 *
 * @param orderingPoint     null when the terminal has none
 * @param tableNumber       null unless dine-in
 * @param deliveryAreaName  null unless delivery
 * @param customer          null when the order has no customer
 * @param createdBy         null only if the user record is gone
 * @param lines             all lines of the order (cancelled ones too), by line number
 * @param kots              KOTs sent from this order, oldest first
 * @param kotLines          the order lines the KOTs refer to, by id (after a merge or split they may be on another order)
 * @param rider             null unless a rider is assigned
 * @param kitchenReady      a READY KOT and none still NEW or PREPARING (P1-KDS-03)
 */
public record OrderView(
        CustomerOrder order,
        LocalDate businessDate,
        String terminalName,
        OrderingPointService.OrderingPointInfo orderingPoint,
        String tableNumber,
        String deliveryAreaName,
        CustomerService.CustomerInfo customer,
        UserService.UserInfo createdBy,
        Set<OrderAction> allowedActions,
        List<OrderLine> lines,
        List<KotService.KotInfo> kots,
        Map<UUID, OrderLine> kotLines,
        RiderService.RiderInfo rider,
        boolean kitchenReady) {
}
