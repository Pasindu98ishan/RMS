package com.santhula.rms.customers.service;

import com.santhula.rms.audit.service.AuditAction;
import com.santhula.rms.audit.service.AuditRecord;
import com.santhula.rms.audit.service.AuditService;
import com.santhula.rms.common.config.RmsProperties;
import com.santhula.rms.common.error.ApiException;
import com.santhula.rms.common.error.ApiException.FieldViolation;
import com.santhula.rms.customers.domain.CreditStatus;
import com.santhula.rms.customers.domain.Customer;
import com.santhula.rms.customers.repo.CustomerRepository;
import jakarta.persistence.criteria.Predicate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Customer records (P1-CRD-01, P1-ORD-08): phone lookup for the POS, quick-create, the admin list and blocking.
 * Phones are stored normalised (spaces and dashes removed) so the lookup finds "077 123-4567" as 0771234567.
 */
@Service
public class CustomerService {

    /** What other modules may know about a customer. {@code blocked}: credit status BLOCKED. */
    public record CustomerInfo(UUID id, String name, String phone, String address, String company, boolean blocked) {
    }

    /** A new customer or the full replacement of one. {@code creditStatus} null on create = ACTIVE. */
    public record CustomerData(String name, String phone, String address, String company, String nic, String notes,
                               String creditStatus) {
    }

    public record Filter(String phone, String q, String creditStatus) {
    }

    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9]{7,15}$");

    private final CustomerRepository customers;
    private final AuditService audit;
    private final RmsProperties properties;

    public CustomerService(CustomerRepository customers, AuditService audit, RmsProperties properties) {
        this.customers = customers;
        this.audit = audit;
        this.properties = properties;
    }

    @Transactional(readOnly = true)
    public Optional<CustomerInfo> info(UUID id) {
        return customers.findById(id).map(CustomerService::info);
    }

    @Transactional(readOnly = true)
    public Page<Customer> find(Filter f, int page, int size) {
        Specification<Customer> spec = (root, query, cb) -> {
            List<Predicate> p = new ArrayList<>();
            p.add(cb.equal(root.get("branchId"), properties.branchId()));
            if (f.phone() != null && !f.phone().isBlank()) {
                p.add(cb.equal(root.get("phone"), normalisePhone(f.phone())));
            }
            if (f.q() != null && !f.q().isBlank()) {
                String like = "%" + f.q().trim().toLowerCase(Locale.ROOT).replace("%", "\\%").replace("_", "\\_") + "%";
                String phoneLike = "%" + normalisePhone(f.q()).replace("%", "\\%").replace("_", "\\_") + "%";
                p.add(cb.or(cb.like(cb.lower(root.get("name")), like, '\\'), cb.like(root.get("phone"), phoneLike, '\\')));
            }
            if (f.creditStatus() != null) {
                p.add(cb.equal(root.get("creditStatus"), CreditStatus.valueOf(f.creditStatus())));
            }
            return cb.and(p.toArray(Predicate[]::new));
        };
        return customers.findAll(spec, PageRequest.of(page, size, Sort.by("name").and(Sort.by("phone"))));
    }

    @Transactional(readOnly = true)
    public Customer get(UUID id) {
        return find(id);
    }

    @Transactional
    public Customer create(CustomerData d) {
        String phone = check(d);
        if (customers.existsByBranchIdAndPhone(properties.branchId(), phone)) {
            throw phoneTaken(phone);
        }
        Customer c = new Customer(properties.branchId(), d.name().trim(), phone, d.address().trim());
        c.update(d.name().trim(), phone, d.address().trim(), trimToNull(d.company()), trimToNull(d.nic()), trimToNull(d.notes()),
                d.creditStatus() == null ? CreditStatus.ACTIVE : CreditStatus.valueOf(d.creditStatus()));
        customers.saveAndFlush(c);
        audit.record(AuditRecord.of(AuditAction.CREATE, "CUSTOMER", c.getId()).after(snapshot(c)).build());
        return c;
    }

    @Transactional
    public Customer update(UUID id, CustomerData d, int expectedVersion) {
        Customer c = find(id);
        if (c.getVersion() != expectedVersion) {
            throw ApiException.versionConflict("customer");
        }
        String phone = check(d);
        if (customers.existsByBranchIdAndPhoneAndIdNot(properties.branchId(), phone, id)) {
            throw phoneTaken(phone);
        }
        Map<String, Object> before = snapshot(c);
        c.update(d.name().trim(), phone, d.address().trim(), trimToNull(d.company()), trimToNull(d.nic()), trimToNull(d.notes()),
                CreditStatus.valueOf(d.creditStatus()));
        customers.saveAndFlush(c);
        audit.record(AuditRecord.of(AuditAction.UPDATE, "CUSTOMER", id).before(before).after(snapshot(c)).build());
        return c;
    }

    /** Lookup by phone for the dev seeder ("never overwrites"). */
    @Transactional(readOnly = true)
    public boolean phoneExists(String phone) {
        return customers.existsByBranchIdAndPhone(properties.branchId(), normalisePhone(phone));
    }

    // ------------------------------------------------------------------ helpers

    /** Spaces, dashes, dots and brackets removed. */
    public static String normalisePhone(String phone) {
        return phone == null ? null : phone.trim().replaceAll("[\\s\\-.()]", "");
    }

    private static String check(CustomerData d) {
        List<FieldViolation> errors = new ArrayList<>();
        if (d.name() == null || d.name().isBlank()) {
            errors.add(new FieldViolation("name", "Enter the customer's name"));
        }
        if (d.address() == null || d.address().isBlank()) {
            errors.add(new FieldViolation("address", "Enter the customer's address"));
        }
        String phone = normalisePhone(d.phone());
        if (phone == null || !PHONE.matcher(phone).matches()) {
            errors.add(new FieldViolation("phone", "Enter a phone number of 7 to 15 digits"));
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        return phone;
    }

    private Customer find(UUID id) {
        return customers.findById(id).orElseThrow(() -> ApiException.notFound("This customer"));
    }

    private static CustomerInfo info(Customer c) {
        return new CustomerInfo(c.getId(), c.getName(), c.getPhone(), c.getAddress(), c.getCompany(),
                c.getCreditStatus() == CreditStatus.BLOCKED);
    }

    private static ApiException phoneTaken(String phone) {
        return ApiException.conflict("CUSTOMER_PHONE_TAKEN", "Phone already used",
                "A customer with phone " + phone + " already exists. Look the customer up instead.");
    }

    private static String trimToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static Map<String, Object> snapshot(Customer c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", c.getName());
        m.put("phone", c.getPhone());
        m.put("address", c.getAddress());
        m.put("company", c.getCompany());
        m.put("nic", c.getNic());
        m.put("notes", c.getNotes());
        m.put("creditStatus", c.getCreditStatus().name());
        return m;
    }
}
