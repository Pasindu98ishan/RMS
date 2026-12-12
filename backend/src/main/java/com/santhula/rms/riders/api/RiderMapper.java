package com.santhula.rms.riders.api;

import com.santhula.rms.api.generated.model.Rider;
import java.time.ZoneOffset;

/** Rider entity → generated DTO (ADR-005). */
final class RiderMapper {

    private RiderMapper() {
    }

    static Rider rider(com.santhula.rms.riders.domain.Rider r) {
        return new Rider(r.getId(), r.getName(), r.getPhone(), r.isActive(), r.getVersion(),
                r.getCreatedAt().atOffset(ZoneOffset.UTC), r.getUpdatedAt().atOffset(ZoneOffset.UTC));
    }
}
