package com.santhula.rms.riders.repo;

import com.santhula.rms.riders.domain.Rider;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RiderRepository extends JpaRepository<Rider, UUID> {

    List<Rider> findByBranchId(UUID branchId);

    boolean existsByBranchIdAndPhoneAndActiveTrue(UUID branchId, String phone);

    boolean existsByBranchIdAndPhoneAndActiveTrueAndIdNot(UUID branchId, String phone, UUID id);
}
