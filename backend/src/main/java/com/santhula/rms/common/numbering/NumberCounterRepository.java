package com.santhula.rms.common.numbering;

import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The number_counter table, used with single SQL statements (like AuthAttemptsRepository): the UPDATE … RETURNING
 * locks the counter row until the caller's transaction ends, so parallel callers queue on it and each gets the
 * next number. If the transaction rolls back, the increment rolls back too, so no number is skipped.
 */
@Repository
public class NumberCounterRepository {

    private static final String CREATE_IF_MISSING = """
            INSERT INTO number_counter (id, branch_id, name, next_value)
            VALUES (:id, :branchId, :name, 1)
            ON CONFLICT (branch_id, name) DO NOTHING""";

    private static final String TAKE_NEXT = """
            UPDATE number_counter SET next_value = next_value + 1, updated_at = now()
             WHERE branch_id = :branchId AND name = :name
            RETURNING next_value - 1""";

    private final NamedParameterJdbcTemplate jdbc;

    public NumberCounterRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long takeNext(UUID branchId, String name) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", UUID.randomUUID())
                .addValue("branchId", branchId)
                .addValue("name", name);
        jdbc.update(CREATE_IF_MISSING, params);
        Long value = jdbc.queryForObject(TAKE_NEXT, params, Long.class);
        if (value == null) {
            throw new IllegalStateException("Number counter " + name + " could not be read");
        }
        return value;
    }
}
