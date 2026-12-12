package com.santhula.rms.kitchen.repo;

import com.santhula.rms.kitchen.domain.Kot;
import com.santhula.rms.kitchen.domain.KotStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface KotRepository extends JpaRepository<Kot, UUID> {

    List<Kot> findByOrderIdInOrderBySentAtAscKotNoAsc(Collection<UUID> orderIds);

    /** Row lock: one step of a KOT at a time. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select k from Kot k where k.id = :id")
    Optional<Kot> findByIdForUpdate(@Param("id") UUID id);

    List<Kot> findByKitchenStationIdAndStatusInOrderBySentAtAscKotNoAsc(UUID stationId, Collection<KotStatus> statuses);

    List<Kot> findByStatusInOrderBySentAtAscKotNoAsc(Collection<KotStatus> statuses);

    List<Kot> findByKitchenStationIdAndStatusAndHandedOverAtAfterOrderByHandedOverAtDesc(UUID stationId, KotStatus status, Instant after);

    List<Kot> findByStatusAndHandedOverAtAfterOrderByHandedOverAtDesc(KotStatus status, Instant after);

    /**
     * Orders that are ready to be handed over (P1-KDS-03): at least one READY KOT and none still NEW or PREPARING.
     * Cancelled and handed-over KOTs do not count either way.
     */
    @Query("select distinct k.orderId from Kot k where k.status = com.santhula.rms.kitchen.domain.KotStatus.READY "
            + "and not exists (select 1 from Kot o where o.orderId = k.orderId and o.status in "
            + "(com.santhula.rms.kitchen.domain.KotStatus.NEW, com.santhula.rms.kitchen.domain.KotStatus.PREPARING))")
    Set<UUID> readyOrderIds();

    @Query("select distinct k.orderId from Kot k where k.orderId in :orderIds and k.status <> com.santhula.rms.kitchen.domain.KotStatus.CANCELLED")
    Set<UUID> orderIdsWithLiveKots(@Param("orderIds") java.util.Collection<UUID> orderIds);
}
