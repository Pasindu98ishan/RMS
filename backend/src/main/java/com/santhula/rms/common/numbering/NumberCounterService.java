package com.santhula.rms.common.numbering;

import com.santhula.rms.common.config.RmsProperties;
import java.time.LocalDate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Gap-free human numbers (m1.2-scope.md §3.3): order and KOT numbers per business day, bill numbers per branch
 * (M1.4). Never a DB sequence: a sequence skips values on rollback. The number belongs to the caller's
 * transaction, so it must be called inside one.
 */
@Service
public class NumberCounterService {

    private final NumberCounterRepository counters;
    private final RmsProperties properties;

    public NumberCounterService(NumberCounterRepository counters, RmsProperties properties) {
        this.counters = counters;
        this.properties = properties;
    }

    /** Next order number of the business day (1, 2, 3 …). */
    @Transactional(propagation = Propagation.MANDATORY)
    public int nextOrderNo(LocalDate businessDate) {
        return Math.toIntExact(counters.takeNext(properties.branchId(), "ORDER:" + businessDate));
    }

    /** Next takeaway token of the business day (CR-1): 1, 2, 3 ... gap-free, given to every takeaway order on create. */
    @Transactional(propagation = Propagation.MANDATORY)
    public int nextTokenNo(LocalDate businessDate) {
        return Math.toIntExact(counters.takeNext(properties.branchId(), "TOKEN:" + businessDate));
    }

    /** Next KOT number of the business day. */
    @Transactional(propagation = Propagation.MANDATORY)
    public int nextKotNo(LocalDate businessDate) {
        return Math.toIntExact(counters.takeNext(properties.branchId(), "KOT:" + businessDate));
    }
}
