package com.santhula.rms.customers.domain;

import com.santhula.rms.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.UUID;

/** A customer record (P1-CRD-01, P1-ORD-08). Phone is unique per branch. Credit limits are Phase 4. */
@Entity
@Table(name = "customer")
public class Customer extends BaseEntity {

    @Column(name = "branch_id", nullable = false)
    private UUID branchId;
    @Column(nullable = false)
    private String name;
    @Column(nullable = false)
    private String phone;
    @Column(nullable = false)
    private String address;
    private String company;
    private String nic;
    private String notes;
    @Enumerated(EnumType.STRING)
    @Column(name = "credit_status", nullable = false)
    private CreditStatus creditStatus = CreditStatus.ACTIVE;
    @Column(name = "credit_limit", precision = 12, scale = 2)
    private BigDecimal creditLimit;

    protected Customer() {
    }

    public Customer(UUID branchId, String name, String phone, String address) {
        this.branchId = branchId;
        this.name = name;
        this.phone = phone;
        this.address = address;
    }

    /** Full replacement of the editable fields (optional ones null = cleared). */
    public void update(String name, String phone, String address, String company, String nic, String notes,
                       CreditStatus creditStatus) {
        this.name = name;
        this.phone = phone;
        this.address = address;
        this.company = company;
        this.nic = nic;
        this.notes = notes;
        this.creditStatus = creditStatus;
    }

    public UUID getBranchId() {
        return branchId;
    }

    public String getName() {
        return name;
    }

    public String getPhone() {
        return phone;
    }

    public String getAddress() {
        return address;
    }

    public String getCompany() {
        return company;
    }

    public String getNic() {
        return nic;
    }

    public String getNotes() {
        return notes;
    }

    public CreditStatus getCreditStatus() {
        return creditStatus;
    }
}
