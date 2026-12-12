package com.santhula.rms.kitchen.service;

import com.santhula.rms.audit.service.AuditAction;
import com.santhula.rms.audit.service.AuditRecord;
import com.santhula.rms.audit.service.AuditService;
import com.santhula.rms.auth.service.TerminalService;
import com.santhula.rms.common.config.RmsProperties;
import com.santhula.rms.common.domain.TerminalType;
import com.santhula.rms.common.error.ApiException;
import com.santhula.rms.common.messaging.StompPublisher;
import com.santhula.rms.common.security.CurrentActor;
import com.santhula.rms.kitchen.domain.Kot;
import com.santhula.rms.kitchen.domain.KotLine;
import com.santhula.rms.kitchen.domain.KotStatus;
import com.santhula.rms.kitchen.repo.KotLineRepository;
import com.santhula.rms.kitchen.repo.KotRepository;
import com.santhula.rms.menu.service.KitchenStationService;
import com.santhula.rms.shifts.service.BusinessDayService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The kitchen screen's view of KOTs and the actions on them (P1-KOT-02, P1-KDS-01..04, 08; m1.3-scope.md §3).
 *
 * <p>Station scope (§3.2, §3.13): a user holding KDS_VIEW_ALL (Owner, Manager, Cashier) may read any station; everybody
 * else sees only the station of their KITCHEN terminal. Stepping and undoing a KOT needs KDS_OPERATE <b>and</b> the KITCHEN
 * terminal bound to the KOT's station (403 from any other terminal, whatever the user's permissions).
 */
@Service
public class KitchenBoardService {

    static final String VIEW_ALL = "KDS_VIEW_ALL";
    static final Set<KotStatus> OPEN = EnumSet.of(KotStatus.NEW, KotStatus.PREPARING, KotStatus.READY);
    static final Duration DONE_WINDOW = Duration.ofHours(2);

    /** One line of a ticket. */
    public record LineView(UUID orderLineId, String name, BigDecimal qty, List<String> modifierNames, String note, boolean cancelled) {
    }

    /** A ticket as the screen needs it (contract KitchenKot). Times are UTC instants. */
    public record KotView(UUID id, int kotNo, UUID orderId, int orderNo, String orderType, String serviceMode, KotStatus status,
                          boolean resent, UUID stationId, String stationName, int targetPrepMinutes, String tableNumber,
                          String customerName, String tokenNo, String orderingPointName, Instant sentAt, Instant preparingAt,
                          Instant readyAt, Instant handedOverAt, Integer prepSeconds, boolean otherKitchens,
                          List<String> otherKitchenNames, List<LineView> lines, Instant undoUntil, int version) {
    }

    private final KotRepository kots;
    private final KotLineRepository kotLines;
    private final KotService kotService;
    private final KitchenOrderPort orders;
    private final KitchenStationService stations;
    private final TerminalService terminals;
    private final BusinessDayService businessDays;
    private final AuditService audit;
    private final StompPublisher events;
    private final ApplicationEventPublisher appEvents;
    private final RmsProperties properties;
    private final Clock clock;

    @SuppressWarnings("java:S107")
    public KitchenBoardService(KotRepository kots, KotLineRepository kotLines, KotService kotService, KitchenOrderPort orders,
                               KitchenStationService stations, TerminalService terminals, BusinessDayService businessDays,
                               AuditService audit, StompPublisher events, ApplicationEventPublisher appEvents,
                               RmsProperties properties, Clock clock) {
        this.kots = kots;
        this.kotLines = kotLines;
        this.kotService = kotService;
        this.orders = orders;
        this.stations = stations;
        this.terminals = terminals;
        this.businessDays = businessDays;
        this.audit = audit;
        this.events = events;
        this.appEvents = appEvents;
        this.properties = properties;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ reads

    /** Open KOTs (NEW, PREPARING, READY), oldest first; {@code status} narrows to one (P1-KDS-01, P1-KDS-07). */
    @Transactional(readOnly = true)
    public List<KotView> listOpen(UUID stationId, KotStatus status) {
        UUID scope = readScope(stationId);
        Set<KotStatus> wanted = status == null ? OPEN : EnumSet.of(status);
        if (status != null && !OPEN.contains(status)) {
            throw ApiException.validation("status", "Open tickets are NEW, PREPARING or READY. Handed-over tickets are in the done list.");
        }
        List<Kot> list = scope == null ? kots.findByStatusInOrderBySentAtAscKotNoAsc(wanted)
                : kots.findByKitchenStationIdAndStatusInOrderBySentAtAscKotNoAsc(scope, wanted);
        return views(list);
    }

    /** Handed-over KOTs of the last 2 hours, newest handover first (P1-KDS-02). */
    @Transactional(readOnly = true)
    public List<KotView> listDone(UUID stationId) {
        UUID scope = readScope(stationId);
        Instant after = Instant.now(clock).minus(DONE_WINDOW);
        List<Kot> list = scope == null ? kots.findByStatusAndHandedOverAtAfterOrderByHandedOverAtDesc(KotStatus.HANDED_OVER, after)
                : kots.findByKitchenStationIdAndStatusAndHandedOverAtAfterOrderByHandedOverAtDesc(scope, KotStatus.HANDED_OVER, after);
        return views(list);
    }

    @Transactional(readOnly = true)
    public KotView get(UUID kotId) {
        Kot kot = find(kotId);
        requireStationAccess(kot.getKitchenStationId());
        return views(List.of(kot)).get(0);
    }

    // ------------------------------------------------------------------ steps

    /**
     * One step forward (P1-KDS-02). The same status again is a double tap and changes nothing; any other jump is 409.
     * Stamps the step's time (P1-KDS-08), announces it to the screens and lets the order follow (orders module).
     */
    @Transactional
    public KotView step(UUID kotId, KotStatus requested) {
        Kot kot = lockForChange(kotId);
        if (kot.getStatus() == requested) {
            return views(List.of(kot)).get(0);
        }
        KotStatus from = kot.getStatus();
        if (kot.nextStatus() != requested) {
            throw ApiException.conflict("ILLEGAL_STATUS_TRANSITION", "Not allowed now",
                    "Ticket " + kot.getKotNo() + " cannot go from " + label(from) + " to " + label(requested) + ". The next step is "
                            + (kot.nextStatus() == null ? "none" : label(kot.nextStatus())) + ".");
        }
        kot.advance(requested, Instant.now(clock).truncatedTo(ChronoUnit.MICROS));
        return changed(kot, from, false);
    }

    /** Puts the last step back if it was made less than 10 s ago (P1-KDS-02). */
    @Transactional
    public KotView undo(UUID kotId) {
        Kot kot = lockForChange(kotId);
        if (kot.getStatus() == KotStatus.NEW || kot.getStatus() == KotStatus.CANCELLED) {
            throw ApiException.conflict("ILLEGAL_STATUS_TRANSITION", "Nothing to undo",
                    "Ticket " + kot.getKotNo() + " is " + label(kot.getStatus()) + ": there is no step to undo.");
        }
        if (!kot.canUndo(Instant.now(clock))) {
            throw ApiException.conflict("UNDO_EXPIRED", "Too late to undo",
                    "A step can only be undone for 10 seconds. Ticket " + kot.getKotNo() + " stays " + label(kot.getStatus()) + ".");
        }
        KotStatus from = kot.getStatus();
        kot.undo();
        return changed(kot, from, true);
    }

    /** A copy of the ticket for the same station, labelled RESENT (P1-KDS-04). Allowed unless the order is over. */
    @Transactional
    public KotView resend(UUID kotId) {
        Kot kot = find(kotId);
        KitchenOrderPort.OrderBrief order = orders.orders(List.of(kot.getOrderId())).get(kot.getOrderId());
        if (order == null) {
            throw ApiException.notFound("This order");
        }
        if (Set.of("CLOSED", "MERGED", "VOID").contains(order.status())) {
            throw ApiException.conflict("ILLEGAL_STATUS_TRANSITION", "Not allowed now",
                    "Order " + order.orderNo() + " is " + order.status().replace('_', ' ').toLowerCase() + ", so its tickets cannot be resent.");
        }
        if (kot.getStatus() == KotStatus.CANCELLED) {
            throw ApiException.conflict("ILLEGAL_STATUS_TRANSITION", "Not allowed now", "Ticket " + kot.getKotNo() + " was cancelled.");
        }
        var day = businessDays.currentOpenDay();
        KotService.KotInfo copy = kotService.createResend(kot, order.orderNo(), order.tokenNo(), day.id(), day.businessDate());
        audit.record(AuditRecord.of(AuditAction.CREATE, "KOT", copy.id())
                .after(Map.of("kotNo", copy.kotNo(), "orderNo", order.orderNo(), "resentFromKotNo", kot.getKotNo(), "station", copy.kitchenStationName()))
                .reason("Resent to the kitchen").build());
        return views(List.of(kots.findById(copy.id()).orElseThrow())).get(0);
    }

    private KotView changed(Kot kot, KotStatus from, boolean undo) {
        kots.saveAndFlush(kot);
        KitchenOrderPort.OrderBrief order = orders.orders(List.of(kot.getOrderId())).get(kot.getOrderId());
        int orderNo = order == null ? 0 : order.orderNo();
        Map<String, Object> data = KotService.payload(kot, orderNo, order == null ? null : order.tokenNo());
        events.publish(KotService.KITCHEN_TOPIC + kot.getKitchenStationId(), "KOT_UPDATED", data);
        events.publish(KotService.POS_ORDERS_TOPIC, "KOT_STATUS_CHANGED", data);
        // The order follows the kitchen (status mapping, ORDER_READY): listeners run in this transaction.
        appEvents.publishEvent(new KotStatusChanged(kot.getId(), kot.getOrderId(), kot.getKitchenStationId(), from.name(), kot.getStatus().name(), undo));
        return views(List.of(kot)).get(0);
    }

    // ------------------------------------------------------------------ access (scope §3.2)

    private UUID ownStation() {
        TerminalService.TerminalInfo terminal = terminals.info(CurrentActor.require().terminalId()).orElse(null);
        if (terminal == null || terminal.type() != TerminalType.KITCHEN || terminal.kitchenStationId() == null) {
            throw ApiException.forbidden("FORBIDDEN", "Not allowed", "This terminal is not a kitchen screen.");
        }
        return terminal.kitchenStationId();
    }

    /** The station to read: null = all (only for KDS_VIEW_ALL); a Kitchen terminal may only name its own. */
    private UUID readScope(UUID requested) {
        if (CurrentActor.hasPermission(VIEW_ALL)) {
            if (requested != null) {
                return requested;
            }
            // Decision 13: without a station, a kitchen screen shows its own station, any other terminal every station.
            TerminalService.TerminalInfo terminal = terminals.info(CurrentActor.require().terminalId()).orElse(null);
            return terminal != null && terminal.type() == TerminalType.KITCHEN ? terminal.kitchenStationId() : null;
        }
        UUID own = ownStation();
        if (requested != null && !requested.equals(own)) {
            throw otherStation();
        }
        return own;
    }

    private void requireStationAccess(UUID stationId) {
        if (!CurrentActor.hasPermission(VIEW_ALL) && !ownStation().equals(stationId)) {
            throw otherStation();
        }
    }

    private static ApiException otherStation() {
        return ApiException.forbidden("FORBIDDEN", "Not allowed", "This screen can only work with its own kitchen station.");
    }

    private Kot find(UUID kotId) {
        return kots.findById(kotId).orElseThrow(() -> ApiException.notFound("This ticket"));
    }

    private Kot lockForChange(UUID kotId) {
        Kot kot = kots.findByIdForUpdate(kotId).orElseThrow(() -> ApiException.notFound("This ticket"));
        // Decision 13: only the kitchen screen of the ticket's station steps it; KDS_OPERATE on a POS or admin terminal is not enough.
        if (!ownStation().equals(kot.getKitchenStationId())) {
            throw otherStation();
        }
        return kot;
    }

    private static String label(KotStatus s) {
        return s.name().replace('_', ' ').toLowerCase();
    }

    // ------------------------------------------------------------------ read model

    private List<KotView> views(List<Kot> list) {
        if (list.isEmpty()) {
            return List.of();
        }
        Set<UUID> orderIds = list.stream().map(Kot::getOrderId).collect(Collectors.toSet());
        Map<UUID, KitchenOrderPort.OrderBrief> orderBriefs = orders.orders(orderIds);
        Map<UUID, List<KotLine>> linesByKot = new HashMap<>();
        Set<UUID> lineIds = new HashSet<>();
        for (KotLine l : kotLines.findByKotIdIn(list.stream().map(Kot::getId).toList())) {
            linesByKot.computeIfAbsent(l.getKotId(), k -> new ArrayList<>()).add(l);
            lineIds.add(l.getOrderLineId());
        }
        Map<UUID, KitchenOrderPort.LineBrief> lineBriefs = orders.lines(lineIds);
        // "Other kitchens have the rest of this order": the order's other live KOTs at other stations (§3.6).
        Map<UUID, List<Kot>> byOrder = new HashMap<>();
        for (Kot k : kots.findByOrderIdInOrderBySentAtAscKotNoAsc(orderIds)) {
            byOrder.computeIfAbsent(k.getOrderId(), x -> new ArrayList<>()).add(k);
        }
        Set<UUID> stationIds = new HashSet<>();
        byOrder.values().forEach(l -> l.forEach(k -> stationIds.add(k.getKitchenStationId())));
        Map<UUID, KitchenStationService.StationInfo> stationInfos = stations.infos(stationIds);
        Instant now = Instant.now(clock);

        List<KotView> result = new ArrayList<>();
        for (Kot k : list) {
            KitchenOrderPort.OrderBrief o = orderBriefs.get(k.getOrderId());
            List<String> others = byOrder.getOrDefault(k.getOrderId(), List.of()).stream()
                    .filter(x -> x.getStatus() != KotStatus.CANCELLED && !x.getKitchenStationId().equals(k.getKitchenStationId()))
                    .map(x -> stationInfos.get(x.getKitchenStationId()))
                    .filter(s -> s != null)
                    .map(KitchenStationService.StationInfo::name).distinct().toList();
            List<LineView> lines = linesByKot.getOrDefault(k.getId(), List.of()).stream().map(l -> {
                KitchenOrderPort.LineBrief b = lineBriefs.get(l.getOrderLineId());
                return new LineView(l.getOrderLineId(), b == null ? "" : b.name(), l.getQty(),
                        b == null ? List.of() : b.modifierNames(), b == null ? null : b.note(), l.isCancelled());
            }).toList();
            KitchenStationService.StationInfo station = stationInfos.get(k.getKitchenStationId());
            Instant lastStep = k.lastStepAt();
            Instant undoUntil = lastStep != null && k.canUndo(now) ? lastStep.plus(Kot.UNDO_WINDOW) : null;
            Integer prep = k.getReadyAt() == null ? null : (int) Duration.between(k.getSentAt(), k.getReadyAt()).toSeconds();
            result.add(new KotView(k.getId(), k.getKotNo(), k.getOrderId(), o == null ? 0 : o.orderNo(), o == null ? null : o.orderType(),
                    o == null ? null : o.serviceMode(), k.getStatus(), k.isResent(), k.getKitchenStationId(),
                    station == null ? "" : station.name(), station == null ? 15 : station.targetPrepMinutes(),
                    o == null ? null : o.tableNumber(), o == null ? null : o.customerName(), o == null ? null : o.tokenNo(),
                    o == null ? null : o.orderingPointName(), k.getSentAt(), k.getPreparingAt(), k.getReadyAt(), k.getHandedOverAt(),
                    prep, !others.isEmpty(), others, lines, undoUntil, k.getVersion()));
        }
        return result;
    }
}
