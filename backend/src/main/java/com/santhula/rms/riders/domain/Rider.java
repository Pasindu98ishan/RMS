package com.santhula.rms.riders.domain;

import com.santhula.rms.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.UUID;

/** A rider on the simple rider list (P1-DEL-02). Never deleted, only deactivated. Rider accounts are Phase 4. */
@Entity
@Table(name = "rider")
public class Rider extends BaseEntity {

    @Column(name = "branch_id", nullable = false)
    private UUID branchId;
    @Column(nullable = false)
    private String name;
    @Column(nullable = false)
    private String phone;
    @Column(nullable = false)
    private boolean active = true;

    protected Rider() {
    }

    public Rider(UUID branchId, String name, String phone, boolean active) {
        this.branchId = branchId;
        this.name = name;
        this.phone = phone;
        this.active = active;
    }

    public void update(String name, String phone, boolean active) {
        this.name = name;
        this.phone = phone;
        this.active = active;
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

    public boolean isActive() {
        return active;
    }
}
