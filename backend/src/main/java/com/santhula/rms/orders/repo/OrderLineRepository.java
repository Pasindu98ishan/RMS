package com.santhula.rms.orders.repo;

import com.santhula.rms.orders.domain.OrderLine;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrderLineRepository extends JpaRepository<OrderLine, UUID> {

    List<OrderLine> findByOrderIdOrderByLineNo(UUID orderId);

    List<OrderLine> findByOrderIdIn(Collection<UUID> orderIds);

    @Query("select coalesce(max(l.lineNo), 0) from OrderLine l where l.orderId = :orderId")
    int maxLineNo(@Param("orderId") UUID orderId);

    /** Orders not in a final status with SENT counter lines (CR-3); the caller applies the mode rule. */
    @Query("select distinct l.orderId from OrderLine l, CustomerOrder o where o.id = l.orderId and l.branchId = :branchId "
            + "and l.counterItem = true and l.status = com.santhula.rms.orders.domain.LineStatus.SENT and o.status not in :finalStatuses")
    List<UUID> liveOrderIdsWithSentCounterLines(@Param("branchId") UUID branchId,
                                                @Param("finalStatuses") Collection<com.santhula.rms.orders.domain.OrderStatus> finalStatuses);
}
