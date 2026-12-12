package com.santhula.rms.customers.repo;

import com.santhula.rms.customers.domain.Customer;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface CustomerRepository extends JpaRepository<Customer, UUID>, JpaSpecificationExecutor<Customer> {

    Optional<Customer> findByBranchIdAndPhone(UUID branchId, String phone);

    boolean existsByBranchIdAndPhone(UUID branchId, String phone);

    boolean existsByBranchIdAndPhoneAndIdNot(UUID branchId, String phone, UUID id);
}
