package com.santhula.rms.shifts.repo;

import com.santhula.rms.shifts.domain.BusinessDay;
import com.santhula.rms.shifts.domain.BusinessDayStatus;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface BusinessDayRepository extends JpaRepository<BusinessDay, UUID> {

    Optional<BusinessDay> findByBranchIdAndBusinessDate(UUID branchId, LocalDate businessDate);

    List<BusinessDay> findByBranchIdAndStatus(UUID branchId, BusinessDayStatus status);

    /**
     * Transaction-scoped advisory lock per branch: only one request at a time may open a business day, so two
     * parallel first orders of the day do not both insert it.
     */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended(:lockKey, 0))) l", nativeQuery = true)
    Integer lock(@Param("lockKey") String lockKey);

    default Map<UUID, LocalDate> datesById(Collection<UUID> ids) {
        return findAllById(ids).stream().collect(Collectors.toMap(BusinessDay::getId, BusinessDay::getBusinessDate));
    }
}
