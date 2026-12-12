package com.santhula.rms.customers.api;

import com.santhula.rms.api.generated.model.CreditStatus;
import com.santhula.rms.api.generated.model.Customer;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/** Customer entity → generated DTO (ADR-005: DTOs stay in the api package). */
final class CustomerMapper {

    private CustomerMapper() {
    }

    static Customer customer(com.santhula.rms.customers.domain.Customer c) {
        return new Customer(c.getId(), c.getName(), c.getPhone(), c.getAddress(),
                CreditStatus.fromValue(c.getCreditStatus().name()), c.getVersion(), utc(c.getCreatedAt()), utc(c.getUpdatedAt()))
                .company(c.getCompany())
                .nic(c.getNic())
                .notes(c.getNotes());
    }

    private static OffsetDateTime utc(Instant i) {
        return i == null ? null : i.atOffset(ZoneOffset.UTC);
    }
}
