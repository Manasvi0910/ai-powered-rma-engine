package com.ecommerce.rma.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * JPA persistence model for a single dashboard read-model entry (stand-out:
 * Database Persistence).
 *
 * <p>This is a separate class from {@link com.ecommerce.rma.event.ReturnApprovedEvent}
 * on purpose: the event record is the Kafka wire format (write side of CQRS), and this
 * entity is the persisted read model (query side). {@link com.ecommerce.rma.service.DashboardService}
 * maps between the two so the GraphQL-facing contract in {@code schema.graphqls} stays
 * unchanged regardless of how the read model is stored underneath.
 *
 * <p>{@code customerId} is the primary key: consistent with the previous in-memory
 * {@code Map<String, ReturnApprovedEvent>}, each customer has at most one (the latest)
 * entry in the dashboard.
 */
@Entity
@Table(name = "dashboard_entries")
public class DashboardEntryEntity {

    @Id
    private String customerId;

    private String itemType;

    @Column(length = 2000)
    private String reason;

    private String status;

    /** Required by JPA. */
    protected DashboardEntryEntity() {
    }

    public DashboardEntryEntity(String customerId, String itemType, String reason, String status) {
        this.customerId = customerId;
        this.itemType = itemType;
        this.reason = reason;
        this.status = status;
    }

    public String getCustomerId() {
        return customerId;
    }

    public String getItemType() {
        return itemType;
    }

    public String getReason() {
        return reason;
    }

    public String getStatus() {
        return status;
    }
}
