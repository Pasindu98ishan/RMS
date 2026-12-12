package com.santhula.rms.common.idempotency;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface IdempotencyRecordRepository extends JpaRepository<IdempotencyRecord, UUID> {

    Optional<IdempotencyRecord> findByIdempotencyKeyAndUserIdAndEndpoint(UUID idempotencyKey, UUID userId, String endpoint);

    /**
     * Transaction-scoped Postgres advisory lock on the (user, endpoint, key) triple: a second request with the same
     * key waits here until the first one commits, then finds its record instead of doing the work twice.
     */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended(:lockKey, 0))) l", nativeQuery = true)
    Integer lock(@Param("lockKey") String lockKey);

    @Modifying
    @Query("delete from IdempotencyRecord r where r.createdAt < :before")
    int deleteOlderThan(@Param("before") Instant before);
}
