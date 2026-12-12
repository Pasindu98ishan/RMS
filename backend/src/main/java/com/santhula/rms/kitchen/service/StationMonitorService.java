package com.santhula.rms.kitchen.service;

import com.santhula.rms.auth.service.TerminalService;
import com.santhula.rms.common.config.RmsProperties;
import com.santhula.rms.common.domain.TerminalType;
import com.santhula.rms.common.error.ApiException;
import com.santhula.rms.common.messaging.StompPublisher;
import com.santhula.rms.common.security.CurrentActor;
import com.santhula.rms.kitchen.repo.StationStatusRepository;
import com.santhula.rms.menu.service.KitchenStationService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Station heartbeat and online status (P1-KDS-06, ADR-003, m1.3-scope.md section 3.3). A kitchen screen posts a heartbeat
 * every 10 s; a station with none for 30 s is OFFLINE (STATION_OFFLINE on /topic/pos.alerts) until its next heartbeat
 * (STATION_ONLINE). The clock is injectable, so tests move it instead of waiting.
 */
@Service
public class StationMonitorService {

    public static final Duration INTERVAL = Duration.ofSeconds(10);
    public static final Duration OFFLINE_AFTER = Duration.ofSeconds(30);
    public static final String ALERTS_TOPIC = "/topic/pos.alerts";
    private static final Logger log = LoggerFactory.getLogger(StationMonitorService.class);

    public record Heartbeat(UUID stationId, Instant serverTime, int intervalSeconds, int offlineAfterSeconds) {
    }

    /** {@code connection} is ONLINE, OFFLINE or UNKNOWN (no heartbeat since the server started). */
    public record StationState(UUID stationId, int stationNumber, String stationName, boolean active, String connection,
                               Instant lastHeartbeatAt) {
    }

    private final StationStatusRepository repository;
    private final KitchenStationService stations;
    private final TerminalService terminals;
    private final StompPublisher events;
    private final RmsProperties properties;
    private final Clock clock;

    public StationMonitorService(StationStatusRepository repository, KitchenStationService stations, TerminalService terminals,
                                 StompPublisher events, RmsProperties properties, Clock clock) {
        this.repository = repository;
        this.stations = stations;
        this.terminals = terminals;
        this.events = events;
        this.properties = properties;
        this.clock = clock;
    }

    /** From the KITCHEN terminal of the caller; any other terminal is 403. */
    @Transactional
    public Heartbeat heartbeat() {
        TerminalService.TerminalInfo terminal = terminals.info(CurrentActor.require().terminalId()).orElse(null);
        if (terminal == null || terminal.type() != TerminalType.KITCHEN || terminal.kitchenStationId() == null) {
            throw ApiException.forbidden("FORBIDDEN", "Not allowed", "Only a kitchen screen sends a heartbeat.");
        }
        UUID stationId = terminal.kitchenStationId();
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        boolean wasOnline = repository.lock(stationId).map(StationStatusRepository.Row::online).orElse(false);
        repository.upsert(properties.branchId(), stationId, terminal.id(), now);
        if (!wasOnline) {
            alert("STATION_ONLINE", stationId, now);
        }
        return new Heartbeat(stationId, now, (int) INTERVAL.toSeconds(), (int) OFFLINE_AFTER.toSeconds());
    }

    @Transactional(readOnly = true)
    public List<StationState> statuses() {
        Map<UUID, StationStatusRepository.Row> rows = new HashMap<>();
        repository.all(properties.branchId()).forEach(r -> rows.put(r.stationId(), r));
        return stations.activeStations().stream().map(s -> {
            StationStatusRepository.Row r = rows.get(s.id());
            String connection = r == null ? "UNKNOWN" : r.online() ? "ONLINE" : "OFFLINE";
            return new StationState(s.id(), s.number(), s.name(), s.active(), connection, r == null ? null : r.lastHeartbeatAt());
        }).toList();
    }

    /**
     * Marks every station that has been silent for 30 s as offline and raises STATION_OFFLINE for it. Called every 5 s
     * by the scheduler; tests call it after moving the clock. Returns how many stations went offline.
     */
    @Transactional
    public int checkOffline() {
        Instant now = Instant.now(clock);
        List<StationStatusRepository.Row> gone = repository.markOfflineBefore(now.minus(OFFLINE_AFTER), now.truncatedTo(ChronoUnit.MICROS));
        for (StationStatusRepository.Row r : gone) {
            log.warn("Kitchen station {} is offline: no heartbeat since {}", r.stationId(), r.lastHeartbeatAt());
            alert("STATION_OFFLINE", r.stationId(), r.lastHeartbeatAt());
        }
        return gone.size();
    }

    private void alert(String event, UUID stationId, Instant lastHeartbeatAt) {
        KitchenStationService.StationInfo s = stations.infos(List.of(stationId)).get(stationId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("stationId", stationId);
        data.put("stationNumber", s == null ? 0 : s.number());
        data.put("stationName", s == null ? "" : s.name());
        if (lastHeartbeatAt != null) {
            data.put("lastHeartbeatAt", lastHeartbeatAt.toString());
        }
        events.publish(ALERTS_TOPIC, event, data);
    }
}
