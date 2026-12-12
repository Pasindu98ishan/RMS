package com.santhula.rms.orders.api;

import com.santhula.rms.api.generated.api.OrdersApi;
import com.santhula.rms.api.generated.model.AddOrderLineRequest;
import com.santhula.rms.api.generated.model.AssignRiderRequest;
import com.santhula.rms.api.generated.model.ChangePriceListRequest;
import com.santhula.rms.api.generated.model.CreateOrderRequest;
import com.santhula.rms.api.generated.model.MergeOrdersRequest;
import com.santhula.rms.api.generated.model.MoveOrderTableRequest;
import com.santhula.rms.api.generated.model.Order;
import com.santhula.rms.api.generated.model.OrderStatus;
import com.santhula.rms.api.generated.model.OrderSummaryPage;
import com.santhula.rms.api.generated.model.OrderType;
import com.santhula.rms.api.generated.model.OrderVersionRequest;
import com.santhula.rms.api.generated.model.SplitOrderRequest;
import com.santhula.rms.api.generated.model.SplitOrderResult;
import com.santhula.rms.api.generated.model.TableStatusEntry;
import com.santhula.rms.api.generated.model.UpdateOrderLineRequest;
import com.santhula.rms.api.generated.model.UpdateOrderRequest;
import com.santhula.rms.common.idempotency.IdempotencyService;
import com.santhula.rms.orders.service.DeliveryDispatchService;
import com.santhula.rms.orders.service.HoldService;
import com.santhula.rms.orders.service.OrderLineService;
import com.santhula.rms.orders.service.OrderService;
import com.santhula.rms.orders.service.PriceListChangeService;
import com.santhula.rms.orders.service.SendToKitchenService;
import com.santhula.rms.orders.service.TableOpsService;
import com.santhula.rms.orders.service.TableStatusService;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RestController;

/**
 * Orders API (docs/api/paths/orders.yaml). Every operation needs a terminal session (x-terminal: REQUIRED, checked
 * by the permission interceptor from the contract). Finer permission rules (non dine-in types, custom items) and the
 * state machine are in the services. create, send and split are idempotent per Idempotency-Key.
 */
@RestController
public class OrdersController implements OrdersApi {

    private final OrderService orders;
    private final OrderLineService lines;
    private final SendToKitchenService kitchen;
    private final HoldService holds;
    private final PriceListChangeService priceLists;
    private final TableOpsService tableOps;
    private final TableStatusService tableStatus;
    private final DeliveryDispatchService dispatch;
    private final OrderMapper mapper;
    private final IdempotencyService idempotency;

    @SuppressWarnings("java:S107")
    public OrdersController(OrderService orders, OrderLineService lines, SendToKitchenService kitchen, HoldService holds,
                            PriceListChangeService priceLists, TableOpsService tableOps, TableStatusService tableStatus,
                            DeliveryDispatchService dispatch, OrderMapper mapper, IdempotencyService idempotency) {
        this.orders = orders;
        this.lines = lines;
        this.kitchen = kitchen;
        this.holds = holds;
        this.priceLists = priceLists;
        this.tableOps = tableOps;
        this.tableStatus = tableStatus;
        this.dispatch = dispatch;
        this.mapper = mapper;
        this.idempotency = idempotency;
    }

    @Override
    @PreAuthorize("hasAuthority('ORDER_CREATE')")
    public ResponseEntity<Order> createOrder(UUID idempotencyKey, CreateOrderRequest req) {
        Order body = idempotency.execute(idempotencyKey, "POST /orders", req, HttpStatus.CREATED, Order.class,
                () -> mapper.order(orders.createOrder(mapper.newOrder(req))));
        return ResponseEntity.status(HttpStatus.CREATED).body(body);
    }

    @Override
    @PreAuthorize("hasAuthority('ORDER_VIEW')")
    public ResponseEntity<OrderSummaryPage> listOrders(List<OrderStatus> status, OrderType orderType, Boolean held,
                                                       UUID tableId, UUID terminalId, Boolean kitchenReady, Integer page, Integer size) {
        List<com.santhula.rms.orders.domain.OrderStatus> statuses = new ArrayList<>();
        if (status != null) {
            status.forEach(s -> statuses.add(com.santhula.rms.orders.domain.OrderStatus.valueOf(s.getValue())));
        }
        var filter = new OrderService.OrderFilter(statuses,
                orderType == null ? null : com.santhula.rms.orders.domain.OrderType.valueOf(orderType.getValue()), held, tableId, terminalId, kitchenReady);
        return ResponseEntity.ok(mapper.summaryPage(orders.listOrders(filter, page == null ? 0 : page, size == null ? 50 : size)));
    }

    @Override
    @PreAuthorize("hasAuthority('ORDER_VIEW')")
    public ResponseEntity<Order> getOrder(UUID orderId) {
        return ResponseEntity.ok(mapper.order(orders.getOrder(orderId)));
    }

    @Override
    @PreAuthorize("hasAuthority('ORDER_CREATE')")
    public ResponseEntity<Order> updateOrder(UUID orderId, UpdateOrderRequest req) {
        return ResponseEntity.ok(mapper.order(orders.updateOrder(orderId, mapper.orderUpdate(req))));
    }

    @Override
    @PreAuthorize("hasAuthority('ORDER_CREATE')")
    public ResponseEntity<Order> addOrderLine(UUID orderId, AddOrderLineRequest req) {
        return ResponseEntity.ok(mapper.order(lines.addLine(orderId, mapper.newLine(req))));
    }

    @Override
    @PreAuthorize("hasAuthority('ORDER_CREATE')")
    public ResponseEntity<Order> updateOrderLine(UUID orderId, UUID lineId, UpdateOrderLineRequest req) {
        return ResponseEntity.ok(mapper.order(lines.updateLine(orderId, lineId, mapper.lineChange(req))));
    }

    @Override
    @PreAuthorize("hasAuthority('LINE_CANCEL_BEFORE_KOT')")
    public ResponseEntity<Order> removeOrderLine(Integer version, UUID orderId, UUID lineId) {
        return ResponseEntity.ok(mapper.order(lines.removeLine(orderId, lineId, version)));
    }

    @Override
    @PreAuthorize("hasAuthority('ORDER_CREATE')")
    public ResponseEntity<Order> changeOrderPriceList(UUID orderId, ChangePriceListRequest req) {
        var cmd = new PriceListChangeService.PriceListChange(
                com.santhula.rms.common.domain.PriceList.valueOf(req.getPriceList().getValue()), req.getReason(),
                req.getApproval() == null ? null : req.getApproval().getApproverUsername(),
                req.getApproval() == null ? null : req.getApproval().getPin(), req.getVersion());
        return ResponseEntity.ok(mapper.order(priceLists.change(orderId, cmd)));
    }

    @Override
    @PreAuthorize("hasAuthority('ORDER_CREATE')")
    public ResponseEntity<Order> sendOrderToKitchen(UUID orderId, UUID idempotencyKey, OrderVersionRequest req) {
        Order body = idempotency.execute(idempotencyKey, "POST /orders/" + orderId + "/send", req, HttpStatus.OK, Order.class,
                () -> mapper.order(kitchen.send(orderId, req.getVersion())));
        return ResponseEntity.ok(body);
    }

    @Override
    @PreAuthorize("hasAuthority('ORDER_CREATE')")
    public ResponseEntity<Order> markOrderServed(UUID orderId, OrderVersionRequest req) {
        return ResponseEntity.ok(mapper.order(kitchen.markServed(orderId, req.getVersion())));
    }

    @Override
    @PreAuthorize("hasAuthority('ORDER_CREATE')")
    public ResponseEntity<Order> holdOrder(UUID orderId, OrderVersionRequest req) {
        return ResponseEntity.ok(mapper.order(holds.hold(orderId, req.getVersion())));
    }

    @Override
    @PreAuthorize("hasAuthority('ORDER_CREATE')")
    public ResponseEntity<Order> recallOrder(UUID orderId, OrderVersionRequest req) {
        return ResponseEntity.ok(mapper.order(holds.recall(orderId, req.getVersion())));
    }

    @Override
    @PreAuthorize("hasAuthority('ORDER_TABLE_OPS')")
    public ResponseEntity<Order> moveOrderTable(UUID orderId, MoveOrderTableRequest req) {
        return ResponseEntity.ok(mapper.order(tableOps.move(orderId, req.getTableId(), req.getVersion())));
    }

    @Override
    @PreAuthorize("hasAuthority('ORDER_TABLE_OPS')")
    public ResponseEntity<Order> mergeOrders(UUID orderId, MergeOrdersRequest req) {
        return ResponseEntity.ok(mapper.order(tableOps.merge(orderId, req.getTargetOrderId(), req.getVersion(), req.getTargetVersion())));
    }

    @Override
    @PreAuthorize("hasAuthority('ORDER_TABLE_OPS')")
    public ResponseEntity<SplitOrderResult> splitOrder(UUID orderId, UUID idempotencyKey, SplitOrderRequest req) {
        SplitOrderResult body = idempotency.execute(idempotencyKey, "POST /orders/" + orderId + "/split", req, HttpStatus.CREATED,
                SplitOrderResult.class, () -> {
                    TableOpsService.SplitResult r = tableOps.split(orderId, new ArrayList<>(req.getLineIds()), req.getTableId(),
                            req.getGuests(), req.getVersion());
                    return new SplitOrderResult(mapper.order(r.source()), mapper.order(r.created()));
                });
        return ResponseEntity.status(HttpStatus.CREATED).body(body);
    }

    @Override
    @PreAuthorize("hasAuthority('DELIVERY_MANAGE')")
    public ResponseEntity<Order> assignRider(UUID orderId, AssignRiderRequest req) {
        return ResponseEntity.ok(mapper.order(dispatch.assignRider(orderId, req.getRiderId(), req.getVersion())));
    }

    @Override
    @PreAuthorize("hasAuthority('DELIVERY_MANAGE')")
    public ResponseEntity<Order> markOrderPickedUp(UUID orderId, OrderVersionRequest req) {
        return ResponseEntity.ok(mapper.order(dispatch.markPickedUp(orderId, req.getVersion())));
    }

    @Override
    @PreAuthorize("hasAuthority('DELIVERY_MANAGE')")
    public ResponseEntity<Order> markOrderDelivered(UUID orderId, OrderVersionRequest req) {
        return ResponseEntity.ok(mapper.order(dispatch.markDelivered(orderId, req.getVersion())));
    }

    @Override
    @PreAuthorize("hasAuthority('ORDER_VIEW')")
    public ResponseEntity<List<TableStatusEntry>> getTableStatuses() {
        return ResponseEntity.ok(tableStatus.statuses().stream().map(mapper::tableStatus).toList());
    }
}
