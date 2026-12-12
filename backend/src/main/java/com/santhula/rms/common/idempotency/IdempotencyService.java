package com.santhula.rms.common.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.santhula.rms.common.config.RmsProperties;
import com.santhula.rms.common.error.ApiException;
import com.santhula.rms.common.security.CurrentActor;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Runs an operation marked {@code x-idempotent: true} at most once per Idempotency-Key (conventions.md,
 * Idempotency; m1.2-scope.md §3.15). The key is scoped to the user and the endpoint.
 * <ul>
 *   <li>First call: runs the work and stores its response in the same transaction.</li>
 *   <li>Same key + same body within 24 h: returns the stored response; the work is not run again.</li>
 *   <li>Same key + different body: 422 IDEMPOTENCY_MISMATCH.</li>
 *   <li>A call that fails (any exception) stores nothing, so a retry with the same key runs the work again.</li>
 * </ul>
 * Called by controllers: the response is the generated DTO, serialised with the app's ObjectMapper.
 */
@Service
public class IdempotencyService {

    static final Duration RETENTION = Duration.ofHours(24);

    private final IdempotencyRecordRepository records;
    private final ObjectMapper json;
    private final RmsProperties properties;
    private final Clock clock;

    public IdempotencyService(IdempotencyRecordRepository records, ObjectMapper json, RmsProperties properties, Clock clock) {
        this.records = records;
        this.json = json;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * @param key          the Idempotency-Key header
     * @param endpoint     stable name of the operation, e.g. {@code POST /orders}
     * @param request      the request body (hashed to detect a reused key with a different body)
     * @param status       HTTP status of the successful response, stored with it
     * @param responseType the response class, to read a stored response back
     * @param work         the operation; it joins this transaction
     */
    @Transactional
    public <T> T execute(UUID key, String endpoint, Object request, HttpStatus status, Class<T> responseType, Supplier<T> work) {
        UUID userId = CurrentActor.require().userId();
        records.lock(userId + "|" + endpoint + "|" + key);
        String requestHash = sha256(write(request));
        Instant now = Instant.now(clock);

        Optional<IdempotencyRecord> existing = records.findByIdempotencyKeyAndUserIdAndEndpoint(key, userId, endpoint);
        if (existing.isPresent()) {
            IdempotencyRecord previous = existing.get();
            if (previous.getCreatedAt().isAfter(now.minus(RETENTION))) {
                if (!previous.getRequestHash().equals(requestHash)) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "IDEMPOTENCY_MISMATCH", "Request already used",
                            "This request key was already used for a different request. Start the action again.");
                }
                return read(previous.getResponseBody(), responseType);
            }
            records.delete(previous);   // expired: the key may be used again
            records.flush();
        }

        T response = work.get();
        records.save(new IdempotencyRecord(properties.branchId(), key, endpoint, userId, requestHash, status.value(),
                write(response), now));
        return response;
    }

    /** Deletes records older than 24 h. */
    @Transactional
    public int deleteExpired() {
        return records.deleteOlderThan(Instant.now(clock).minus(RETENTION));
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise " + value.getClass().getSimpleName(), e);
        }
    }

    private <T> T read(String body, Class<T> type) {
        try {
            return json.readValue(body, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot read the stored response as " + type.getSimpleName(), e);
        }
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
