package com.santhula.rms.kitchen.service;

import com.santhula.rms.common.config.RmsProperties;
import com.santhula.rms.common.messaging.StompPublisher;
import com.santhula.rms.common.numbering.NumberCounterService;
import com.santhula.rms.kitchen.domain.Kot;
import com.santhula.rms.kitchen.domain.KotLine;
import com.santhula.rms.kitchen.domain.KotStatus;
import com.santhula.rms.kitchen.repo.KotLineRepository;
import com.santhula.rms.kitchen.repo.KotRepository;
import com.santhula.rms.menu.service.KitchenStationService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * KOT rows created by "send to kitchen" and "resend" (P1-DIN-03, P1-KOT-01, P1-KDS-04): one KOT per kitchen station
 * per send, numbered per business day, pushed to the station screen as KOT_CREATED. Reading the tickets for the
 * screens and stepping them is {@link KitchenBoardService}.
 */
@Service
public class KotService {

    public static final String KITCHEN_TOPIC = "/topic/kitchen.";
    public static final String POS_ORDERS_TOPIC = "/topic/pos.orders";

    /** An order line to put on a KOT. */
    public record NewKotLine(UUID orderLineId, UUID kitchenStationId, BigDecimal qty) {
    }

    public record KotLineInfo(UUID orderLineId, BigDecimal qty, boolean cancelled) {
    }

    /** What other modules may know about a KOT. {@code status} is the KotStatus name. */
    public record KotInfo(UUID id, int kotNo, UUID orderId, UUID kitchenStationId, String kitchenStationName, String status,
                          boolean resent, Instant sentAt, List<KotLineInfo> lines) {
    }

    private final KotRepository kots;
    private final KotLineRepository kotLines;
    private final NumberCounterService numbers;
    private final KitchenStationService stations;
    private final StompPublisher events;
    private final RmsProperties properties;
    private final Clock clock;

    @SuppressWarnings("java:S107")
    public KotService(KotRepository kots, KotLineRepository kotLines, NumberCounterService numbers,
                      KitchenStationService stations, StompPublisher events, RmsProperties properties, Clock clock) {
        this.kots = kots;
        this.kotLines = kotLines;
        this.numbers = numbers;
        this.stations = stations;
        this.events = events;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * One new KOT per station of the given lines, in the order the stations first appear. Runs in the caller's
     * transaction, so the KOT numbers are gap-free with it. Each KOT is announced to its station (KOT_CREATED) after
     * the commit.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<KotInfo> createKots(UUID orderId, int orderNo, String tokenNo, UUID businessDayId, LocalDate businessDate, List<NewKotLine> lines) {
        Map<UUID, List<NewKotLine>> byStation = new LinkedHashMap<>();
        for (NewKotLine l : lines) {
            byStation.computeIfAbsent(l.kitchenStationId(), k -> new ArrayList<>()).add(l);
        }
        List<KotInfo> created = new ArrayList<>();
        Map<UUID, String> names = stations.names(byStation.keySet());
        for (Map.Entry<UUID, List<NewKotLine>> e : byStation.entrySet()) {
            created.add(create(orderId, orderNo, tokenNo, businessDayId, businessDate, e.getKey(), names.getOrDefault(e.getKey(), ""),
                    e.getValue().stream().map(l -> new KotLineInfo(l.orderLineId(), l.qty(), false)).toList(), false));
        }
        return created;
    }

    /**
     * A copy of a KOT for the same station and lines, labelled RESENT (P1-KDS-04), with a new KOT number of the given
     * business day. Lines that were cancelled are left out.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public KotInfo createResend(Kot original, int orderNo, String tokenNo, UUID businessDayId, LocalDate businessDate) {
        List<KotLineInfo> copy = kotLines.findByKotIdIn(List.of(original.getId())).stream().filter(l -> !l.isCancelled())
                .map(l -> new KotLineInfo(l.getOrderLineId(), l.getQty(), false)).toList();
        String name = stations.name(original.getKitchenStationId()).orElse("");
        return create(original.getOrderId(), orderNo, tokenNo, businessDayId, businessDate, original.getKitchenStationId(), name, copy, true);
    }

    private KotInfo create(UUID orderId, int orderNo, String tokenNo, UUID businessDayId, LocalDate businessDate, UUID stationId,
                           String stationName, List<KotLineInfo> lines, boolean resent) {
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        Kot kot = kots.save(new Kot(properties.branchId(), businessDayId, numbers.nextKotNo(businessDate), orderId, stationId, now, resent));
        for (KotLineInfo l : lines) {
            kotLines.save(new KotLine(properties.branchId(), kot.getId(), l.orderLineId(), l.qty()));
        }
        kots.flush();
        kotLines.flush();
        events.publish(KITCHEN_TOPIC + stationId, "KOT_CREATED", payload(kot, orderNo, tokenNo));
        return new KotInfo(kot.getId(), kot.getKotNo(), orderId, stationId, stationName, kot.getStatus().name(), resent, now, lines);
    }

    /** The event payload of a KOT (components/events.yaml KotEventPayload); {@code tokenNo} null = left out. */
    static Map<String, Object> payload(Kot kot, int orderNo, String tokenNo) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("kotId", kot.getId());
        data.put("kotNo", kot.getKotNo());
        data.put("orderId", kot.getOrderId());
        data.put("orderNo", orderNo);
        if (tokenNo != null) {
            data.put("tokenNo", tokenNo);
        }
        data.put("stationId", kot.getKitchenStationId());
        data.put("status", kot.getStatus().name());
        data.put("resent", kot.isResent());
        return data;
    }

    /** KOTs sent from the given orders, oldest first, with their lines. */
    @Transactional(readOnly = true)
    public List<KotInfo> kotsOf(Collection<UUID> orderIds) {
        if (orderIds.isEmpty()) {
            return List.of();
        }
        List<Kot> list = kots.findByOrderIdInOrderBySentAtAscKotNoAsc(orderIds);
        if (list.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<KotLineInfo>> lines = new HashMap<>();
        for (KotLine l : kotLines.findByKotIdIn(list.stream().map(Kot::getId).toList())) {
            lines.computeIfAbsent(l.getKotId(), k -> new ArrayList<>()).add(new KotLineInfo(l.getOrderLineId(), l.getQty(), l.isCancelled()));
        }
        Set<UUID> stationIds = new HashSet<>();
        list.forEach(k -> stationIds.add(k.getKitchenStationId()));
        Map<UUID, String> names = stations.names(stationIds);
        return list.stream().map(k -> new KotInfo(k.getId(), k.getKotNo(), k.getOrderId(), k.getKitchenStationId(),
                names.getOrDefault(k.getKitchenStationId(), ""), k.getStatus().name(), k.isResent(), k.getSentAt(),
                lines.getOrDefault(k.getId(), List.of()))).toList();
    }

    /** KotStatus names of every KOT of an order (cancelled ones included), for the order status mapping. */
    @Transactional(readOnly = true)
    public List<String> statusesOf(UUID orderId) {
        return kots.findByOrderIdInOrderBySentAtAscKotNoAsc(List.of(orderId)).stream().map(k -> k.getStatus().name()).toList();
    }

    /**
     * Which of the given orders are ready to be handed over (P1-KDS-03): a READY KOT and none still NEW or PREPARING.
     * The order screens show it as {@code kitchenReady}.
     */
    @Transactional(readOnly = true)
    public Set<UUID> readyAmong(Collection<UUID> orderIds) {
        if (orderIds.isEmpty()) {
            return Set.of();
        }
        Set<UUID> ready = new LinkedHashSet<>(kots.readyOrderIds());
        ready.retainAll(orderIds);
        return ready;
    }

    /** Which of the given orders have a KOT that is not cancelled (CR-3: an order with one is not counter-only). */
    @Transactional(readOnly = true)
    public Set<UUID> withLiveKots(Collection<UUID> orderIds) {
        if (orderIds.isEmpty()) {
            return Set.of();
        }
        return kots.orderIdsWithLiveKots(orderIds);
    }

    /** Every order that is ready to be handed over now (the POS Ready list filter). */
    @Transactional(readOnly = true)
    public Set<UUID> allReadyOrderIds() {
        return kots.readyOrderIds();
    }
}
