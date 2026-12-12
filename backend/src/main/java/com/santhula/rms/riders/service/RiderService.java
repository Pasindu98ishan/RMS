package com.santhula.rms.riders.service;

import com.santhula.rms.audit.service.AuditAction;
import com.santhula.rms.audit.service.AuditRecord;
import com.santhula.rms.audit.service.AuditService;
import com.santhula.rms.common.config.RmsProperties;
import com.santhula.rms.common.error.ApiException;
import com.santhula.rms.common.error.ApiException.FieldViolation;
import com.santhula.rms.riders.domain.Rider;
import com.santhula.rms.riders.repo.RiderRepository;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The rider list (P1-DEL-02). Phones are stored normalised and are unique among active riders. */
@Service
public class RiderService {

    /** What other modules may know about a rider. */
    public record RiderInfo(UUID id, String name, String phone, boolean active) {
    }

    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9]{7,15}$");

    private final RiderRepository riders;
    private final AuditService audit;
    private final RmsProperties properties;

    public RiderService(RiderRepository riders, AuditService audit, RmsProperties properties) {
        this.riders = riders;
        this.audit = audit;
        this.properties = properties;
    }

    @Transactional(readOnly = true)
    public List<Rider> list(Boolean active) {
        return riders.findByBranchId(properties.branchId()).stream()
                .filter(r -> active == null || r.isActive() == active)
                .sorted(Comparator.comparing((Rider r) -> r.getName().toLowerCase(Locale.ROOT)).thenComparing(Rider::getPhone))
                .toList();
    }

    @Transactional(readOnly = true)
    public Optional<RiderInfo> info(UUID id) {
        return riders.findById(id).map(RiderService::info);
    }

    @Transactional(readOnly = true)
    public Map<UUID, RiderInfo> infos(Collection<UUID> ids) {
        return ids.isEmpty() ? Map.of() : riders.findAllById(ids).stream().collect(Collectors.toMap(Rider::getId, RiderService::info));
    }

    @Transactional
    public Rider create(String name, String phone, Boolean active) {
        String normalised = check(name, phone);
        boolean isActive = active == null || active;
        if (isActive && riders.existsByBranchIdAndPhoneAndActiveTrue(properties.branchId(), normalised)) {
            throw phoneTaken(normalised);
        }
        Rider r = riders.saveAndFlush(new Rider(properties.branchId(), name.trim(), normalised, isActive));
        audit.record(AuditRecord.of(AuditAction.CREATE, "RIDER", r.getId()).after(snapshot(r)).build());
        return r;
    }

    @Transactional
    public Rider update(UUID id, String name, String phone, boolean active, int expectedVersion) {
        Rider r = riders.findById(id).orElseThrow(() -> ApiException.notFound("This rider"));
        if (r.getVersion() != expectedVersion) {
            throw ApiException.versionConflict("rider");
        }
        String normalised = check(name, phone);
        if (active && riders.existsByBranchIdAndPhoneAndActiveTrueAndIdNot(properties.branchId(), normalised, id)) {
            throw phoneTaken(normalised);
        }
        Map<String, Object> before = snapshot(r);
        r.update(name.trim(), normalised, active);
        riders.saveAndFlush(r);
        audit.record(AuditRecord.of(AuditAction.UPDATE, "RIDER", id).before(before).after(snapshot(r)).build());
        return r;
    }

    /** For the dev seeder ("never overwrites"). */
    @Transactional(readOnly = true)
    public boolean activePhoneExists(String phone) {
        return riders.existsByBranchIdAndPhoneAndActiveTrue(properties.branchId(), normalise(phone));
    }

    private static String check(String name, String phone) {
        List<FieldViolation> errors = new ArrayList<>();
        if (name == null || name.isBlank()) {
            errors.add(new FieldViolation("name", "Enter the rider's name"));
        }
        String normalised = normalise(phone);
        if (normalised == null || !PHONE.matcher(normalised).matches()) {
            errors.add(new FieldViolation("phone", "Enter a phone number of 7 to 15 digits"));
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        return normalised;
    }

    private static String normalise(String phone) {
        return phone == null ? null : phone.trim().replaceAll("[\\s\\-.()]", "");
    }

    private static RiderInfo info(Rider r) {
        return new RiderInfo(r.getId(), r.getName(), r.getPhone(), r.isActive());
    }

    private static ApiException phoneTaken(String phone) {
        return ApiException.conflict("RIDER_PHONE_TAKEN", "Phone already used", "An active rider already has phone " + phone + ".");
    }

    private static Map<String, Object> snapshot(Rider r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", r.getName());
        m.put("phone", r.getPhone());
        m.put("active", r.isActive());
        return m;
    }
}
