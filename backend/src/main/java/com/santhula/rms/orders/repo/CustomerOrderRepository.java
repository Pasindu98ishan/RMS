package com.santhula.rms.orders.repo;

import com.santhula.rms.orders.domain.CustomerOrder;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CustomerOrderRepository extends JpaRepository<CustomerOrder, UUID>, JpaSpecificationExecutor<CustomerOrder> {

    /** One order with its type parts in a single query (reads). */
    @Query("select o from CustomerOrder o left join fetch o.dineIn left join fetch o.takeaway left join fetch o.delivery where o.id = :id")
    java.util.Optional<CustomerOrder> findWithParts(@Param("id") UUID id);

    /** Several orders with their type parts in one query (kitchen tickets). */
    @Query("select o from CustomerOrder o left join fetch o.dineIn left join fetch o.takeaway left join fetch o.delivery where o.id in :ids")
    java.util.List<CustomerOrder> findAllWithParts(@Param("ids") java.util.Collection<UUID> ids);

    /** Row lock (SELECT … FOR UPDATE): one change of an order at a time; the version check follows. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from CustomerOrder o where o.id = :id")
    java.util.Optional<CustomerOrder> findByIdForUpdate(@Param("id") UUID id);

    /** Open dine-in orders on the tables (not released), oldest first. */
    @Query("select o from CustomerOrder o join fetch o.dineIn d left join fetch o.takeaway left join fetch o.delivery "
            + "where d.tableId in :tableIds and d.releasedAt is null order by o.createdAt")
    java.util.List<CustomerOrder> openOnTables(@Param("tableIds") java.util.Collection<UUID> tableIds);

    /** True when an open dine-in order is on the table (its order_dine_in row is not released). */
    @Query("select count(d) > 0 from OrderDineIn d where d.tableId = :tableId and d.releasedAt is null")
    boolean tableHasOpenOrder(@Param("tableId") UUID tableId);
}
