package com.santhula.rms.floor.repo;

import com.santhula.rms.floor.domain.DiningTable;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DiningTableRepository extends JpaRepository<DiningTable, UUID> {

    List<DiningTable> findByBranchId(UUID branchId);

    Optional<DiningTable> findByBranchIdAndNumberIgnoreCase(UUID branchId, String number);

    boolean existsByBranchIdAndNumberIgnoreCaseAndIdNot(UUID branchId, String number, UUID id);

    boolean existsByBranchIdAndNumberIgnoreCase(UUID branchId, String number);

    /** Row lock (SELECT … FOR UPDATE): serialises "is this table free?" checks of parallel orders. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from DiningTable t where t.id = :id")
    Optional<DiningTable> findByIdForUpdate(@Param("id") UUID id);
}
