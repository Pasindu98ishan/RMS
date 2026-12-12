package com.santhula.rms.orders.domain;

import com.santhula.rms.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.UUID;

/** A modifier option chosen on a line, with the option name and price delta at the time it was chosen. */
@Entity
@Table(name = "order_line_modifier")
public class OrderLineModifier extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_line_id", nullable = false)
    private OrderLine line;
    @Column(name = "branch_id", nullable = false)
    private UUID branchId;
    @Column(name = "modifier_option_id", nullable = false)
    private UUID modifierOptionId;
    @Column(name = "name_snapshot", nullable = false)
    private String nameSnapshot;
    @Column(name = "price_delta", nullable = false, precision = 12, scale = 2)
    private BigDecimal priceDelta;

    protected OrderLineModifier() {
    }

    OrderLineModifier(OrderLine line, UUID branchId, UUID modifierOptionId, String name, BigDecimal priceDelta) {
        this.line = line;
        this.branchId = branchId;
        this.modifierOptionId = modifierOptionId;
        this.nameSnapshot = name.length() > 50 ? name.substring(0, 50) : name;
        this.priceDelta = priceDelta.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    public UUID getModifierOptionId() {
        return modifierOptionId;
    }

    public String getNameSnapshot() {
        return nameSnapshot;
    }

    public BigDecimal getPriceDelta() {
        return priceDelta;
    }
}
