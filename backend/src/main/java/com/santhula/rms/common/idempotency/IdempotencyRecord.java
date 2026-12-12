package com.santhula.rms.common.idempotency;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Persistable;

/**
 * The stored result of one request sent with an Idempotency-Key (conventions.md, Idempotency). Written once in the
 * same transaction as the work it describes, never changed; deleted after 24 h.
 */
@Entity
@Table(name = "idempotency_record")
public class IdempotencyRecord implements Persistable<UUID> {

    @Id
    private UUID id = UUID.randomUUID();
    @Column(name = "branch_id", nullable = false)
    private UUID branchId;
    @Column(name = "key", nullable = false)
    private UUID idempotencyKey;
    @Column(nullable = false)
    private String endpoint;
    @Column(name = "user_id", nullable = false)
    private UUID userId;
    @Column(name = "request_hash", nullable = false)
    private String requestHash;
    @Column(name = "response_status", nullable = false)
    private int responseStatus;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "response_body")
    private String responseBody;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected IdempotencyRecord() {
    }

    public IdempotencyRecord(UUID branchId, UUID idempotencyKey, String endpoint, UUID userId, String requestHash,
                             int responseStatus, String responseBody, Instant createdAt) {
        this.branchId = branchId;
        this.idempotencyKey = idempotencyKey;
        this.endpoint = endpoint;
        this.userId = userId;
        this.requestHash = requestHash;
        this.responseStatus = responseStatus;
        this.responseBody = responseBody;
        this.createdAt = createdAt;
    }

    @Override
    public UUID getId() {
        return id;
    }

    /** Append-only: every instance is a new row (saved without a SELECT first). */
    @Override
    public boolean isNew() {
        return true;
    }

    public String getRequestHash() {
        return requestHash;
    }

    public int getResponseStatus() {
        return responseStatus;
    }

    public String getResponseBody() {
        return responseBody;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
