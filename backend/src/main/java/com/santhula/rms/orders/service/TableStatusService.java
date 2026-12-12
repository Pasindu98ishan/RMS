package com.santhula.rms.orders.service;

import com.santhula.rms.floor.service.FloorService;
import com.santhula.rms.orders.domain.CustomerOrder;
import com.santhula.rms.orders.domain.TableStatus;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Live table status for the POS floor plan (P1-DIN-04, §3.12). Derived, never stored: FREE when no open dine-in order
 * is on the table, OCCUPIED otherwise (BILL_PRINTED arrives with bills in M1.4). Kept fresh on the clients by
 * TABLE_STATUS_CHANGED on /topic/pos.orders.
 */
@Service
public class TableStatusService {

    /** One open order on a table. */
    public record TableOrder(UUID orderId, int orderNo, String status, int guests, java.math.BigDecimal total) {
    }

    public record TableStatusView(UUID tableId, String tableNumber, TableStatus status, List<TableOrder> orders) {
    }

    private final OrderContext ctx;

    public TableStatusService(OrderContext ctx) {
        this.ctx = ctx;
    }

    @Transactional(readOnly = true)
    public List<TableStatusView> statuses() {
        List<FloorService.TableInfo> tables = ctx.floor.activeTables();
        Map<UUID, List<TableOrder>> byTable = new HashMap<>();
        if (!tables.isEmpty()) {
            for (CustomerOrder o : ctx.orders.openOnTables(tables.stream().map(FloorService.TableInfo::id).toList())) {
                byTable.computeIfAbsent(o.getDineIn().getTableId(), k -> new ArrayList<>())
                        .add(new TableOrder(o.getId(), o.getOrderNo(), o.getStatus().name(), o.getDineIn().getGuests(), o.getTotal()));
            }
        }
        return tables.stream().map(t -> {
            List<TableOrder> orders = byTable.getOrDefault(t.id(), List.of());
            return new TableStatusView(t.id(), t.number(), orders.isEmpty() ? TableStatus.FREE : TableStatus.OCCUPIED, orders);
        }).toList();
    }
}
