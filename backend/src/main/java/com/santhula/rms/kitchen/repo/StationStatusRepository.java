package com.santhula.rms.kitchen.repo;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The station_status table with single SQL statements (like NumberCounterRepository): a heartbeat every 10 s per
 * station does not need an entity. The row of a station is locked while its heartbeat is recorded.
 */
@Repository
public class StationStatusRepository {

    /** One row; {@code online} is what the last heartbeat or the offline check left. */
    public record Row(UUID stationId, Instant lastHeartbeatAt, boolean online) {
    }

    private final NamedParameterJdbcTemplate jdbc;

    public StationStatusRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Row> lock(UUID stationId) {
        return jdbc.query("SELECT kitchen_station_id, last_heartbeat_at, online FROM station_status WHERE kitchen_station_id = :id FOR UPDATE",
                new MapSqlParameterSource("id", stationId), (rs, i) -> row(rs.getObject(1, UUID.class), rs.getObject(2, OffsetDateTime.class), rs.getBoolean(3)))
                .stream().findFirst();
    }

    public void upsert(UUID branchId, UUID stationId, UUID terminalId, Instant at) {
        jdbc.update("""
                INSERT INTO station_status (kitchen_station_id, branch_id, terminal_id, last_heartbeat_at, online, updated_at)
                VALUES (:id, :branch, :terminal, :at, true, :at)
                ON CONFLICT (kitchen_station_id) DO UPDATE
                   SET terminal_id = :terminal, last_heartbeat_at = :at, online = true, updated_at = :at""",
                new MapSqlParameterSource().addValue("id", stationId).addValue("branch", branchId).addValue("terminal", terminalId)
                        .addValue("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC)));
    }

    public List<Row> all(UUID branchId) {
        return jdbc.query("SELECT kitchen_station_id, last_heartbeat_at, online FROM station_status WHERE branch_id = :b",
                new MapSqlParameterSource("b", branchId), (rs, i) -> row(rs.getObject(1, UUID.class), rs.getObject(2, OffsetDateTime.class), rs.getBoolean(3)));
    }

    /** Marks every online station whose last heartbeat is before {@code cutoff} as offline and returns them. */
    public List<Row> markOfflineBefore(Instant cutoff, Instant now) {
        return jdbc.query("""
                UPDATE station_status SET online = false, updated_at = :now
                 WHERE online AND last_heartbeat_at < :cutoff
                RETURNING kitchen_station_id, last_heartbeat_at, online""",
                new MapSqlParameterSource().addValue("cutoff", OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC))
                        .addValue("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC)),
                (rs, i) -> row(rs.getObject(1, UUID.class), rs.getObject(2, OffsetDateTime.class), rs.getBoolean(3)));
    }

    private static Row row(UUID id, OffsetDateTime at, boolean online) {
        return new Row(id, at.toInstant(), online);
    }
}
