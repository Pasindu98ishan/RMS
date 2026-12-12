package com.santhula.rms.shifts.service;

import com.santhula.rms.common.config.RmsProperties;
import com.santhula.rms.common.error.ApiException;
import com.santhula.rms.settings.service.SettingsService;
import com.santhula.rms.shifts.domain.BusinessDay;
import com.santhula.rms.shifts.domain.BusinessDayStatus;
import com.santhula.rms.shifts.repo.BusinessDayRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The business day orders belong to (m1.2-scope.md §3.2). There is no "open day" screen: the first order after
 * the day start time (Settings → Business day) opens the day for the current business date.
 */
@Service
public class BusinessDayService {

    private static final Logger log = LoggerFactory.getLogger(BusinessDayService.class);

    /** What other modules may know about a business day. */
    public record BusinessDayInfo(UUID id, LocalDate businessDate) {
    }

    private final BusinessDayRepository days;
    private final SettingsService settings;
    private final RmsProperties properties;
    private final Clock clock;

    public BusinessDayService(BusinessDayRepository days, SettingsService settings, RmsProperties properties, Clock clock) {
        this.days = days;
        this.settings = settings;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * The OPEN business day for the current business date, opening it if this is its first order. 409
     * BUSINESS_DAY_CLOSED when day-end has already closed today's day.
     *
     * <p>M1.2 interim (no day-end yet, decision §3.2): opening a new day closes an earlier day that is still open,
     * because only one day per branch may be open. From M1.5 day-end closes days and this becomes a check.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public BusinessDayInfo currentOpenDay() {
        LocalDate date = settings.currentBusinessDate();
        Optional<BusinessDay> today = days.findByBranchIdAndBusinessDate(properties.branchId(), date);
        if (today.isEmpty()) {
            days.lock("business_day|" + properties.branchId());
            today = days.findByBranchIdAndBusinessDate(properties.branchId(), date);   // another request may have opened it meanwhile
        }
        BusinessDay day = today.orElseGet(() -> open(date));
        if (!day.isOpen()) {
            throw ApiException.conflict("BUSINESS_DAY_CLOSED", "Business day closed",
                    "The business day " + date + " is already closed. New orders start after the next day start time.");
        }
        return new BusinessDayInfo(day.getId(), day.getBusinessDate());
    }

    /** The day of the current business date, if it was opened (no side effects: nothing is opened or closed). */
    @Transactional(readOnly = true)
    public Optional<BusinessDayInfo> today() {
        return days.findByBranchIdAndBusinessDate(properties.branchId(), settings.currentBusinessDate())
                .map(d -> new BusinessDayInfo(d.getId(), d.getBusinessDate()));
    }

    /** Business dates of the given days (ids that do not exist are left out). */
    @Transactional(readOnly = true)
    public java.util.Map<UUID, LocalDate> dates(java.util.Collection<UUID> ids) {
        return ids.isEmpty() ? java.util.Map.of() : days.datesById(ids);
    }

    private BusinessDay open(LocalDate date) {
        Instant now = Instant.now(clock);
        for (BusinessDay earlier : days.findByBranchIdAndStatus(properties.branchId(), BusinessDayStatus.OPEN)) {
            earlier.close(now, null);
            log.info("Business day {} closed automatically: business day {} is opening (no day-end before M1.5)",
                    earlier.getBusinessDate(), date);
        }
        days.flush();   // the partial unique index allows one OPEN day per branch
        BusinessDay day = days.saveAndFlush(new BusinessDay(properties.branchId(), date, now));
        log.info("Business day {} opened", date);
        return day;
    }
}
