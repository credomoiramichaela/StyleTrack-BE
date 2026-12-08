package com.styletrack.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

/**
 * Append-only backtrack of customer deletions and restores: who did it, when, why, and what the customer looked
 * like at that moment. Kept even after the customer is restored.
 */
@Entity
@Table(name = "customer_archive_records", indexes = {
        @Index(name = "idx_customer_archive_customer", columnList = "customer_id")
})
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
@ToString(callSuper = true)
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class CustomerArchiveRecord extends BaseEntity {

    public enum Action {
        ARCHIVED,
        RESTORED
    }

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Action action;

    private Long performedByUserId;

    @Column(length = 120)
    private String performedByName;

    @Column(length = 500)
    private String reason;

    @Column(nullable = false, length = 120)
    private String customerName;

    @Column(length = 30)
    private String customerPhone;

    @Column(length = 120)
    private String customerEmail;

    private int loyaltyPoints;

    private int completedVisits;
}
