package com.ecommerce.rma.service;

import com.ecommerce.rma.entity.DashboardEntryEntity;
import com.ecommerce.rma.event.ReturnApprovedEvent;
import com.ecommerce.rma.repository.DashboardRepository;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.List;

import static com.ecommerce.rma.config.KafkaLocalConfig.RETURNS_TOPIC;

/**
 * CQRS read-model service for the RMA dashboard.
 *
 * <p>This service is the <b>consumer</b> side of the event pipeline. It listens on
 * the {@code "returns-topic"} Kafka topic, receives {@link ReturnApprovedEvent}
 * messages, and maintains a read model of approved/pending returns that can be
 * queried via GraphQL.
 *
 * <h2>CQRS Pattern</h2>
 * <ul>
 *   <li><b>Command side (write):</b> {@code RmaService} processes the return and
 *       publishes events to Kafka.</li>
 *   <li><b>Query side (read):</b> {@code DashboardService} consumes those events
 *       and maintains the read-model used by the GraphQL query.</li>
 * </ul>
 * This separation means the dashboard can be queried at any time without touching
 * the write path, and the read-model can be rebuilt by replaying events.
 *
 * <h2>Stand-out: Database Persistence</h2>
 * The read model is backed by a {@link DashboardRepository} (Spring Data JPA) over a
 * file-based embedded H2 database, rather than an in-memory map, so dashboard state
 * survives application restarts. {@link DashboardEntryEntity} is the persisted shape;
 * this service maps it back to {@link ReturnApprovedEvent} so the GraphQL-facing
 * contract is unaffected by the storage change.
 */
@Service
public class DashboardService {

    private final DashboardRepository repository;

    public DashboardService(DashboardRepository repository) {
        this.repository = repository;
    }

    /**
     * Consumes approved/pending return events from Kafka and upserts them into the
     * persisted read-model, keyed by {@code customerId}.
     */
    @KafkaListener(topics = RETURNS_TOPIC, groupId = "dashboard-group")
    public void onReturnApproved(ReturnApprovedEvent event) {
        repository.save(new DashboardEntryEntity(
                event.customerId(), event.itemType(), event.reason(), event.status()));
        System.out.println("[DashboardService] Stored approved return: " + event);
    }

    /**
     * Returns all currently stored return events from the read-model (a mix of
     * {@code APPROVED} and {@code PENDING} entries). Called by
     * {@link com.ecommerce.rma.controller.DashboardController} to serve the GraphQL
     * {@code returnsDashboard} query.
     *
     * @return a snapshot of all approved/pending return events
     */
    public Collection<ReturnApprovedEvent> getDashboard() {
        List<DashboardEntryEntity> entities = repository.findAll();
        return entities.stream()
                .map(e -> new ReturnApprovedEvent(e.getCustomerId(), e.getItemType(), e.getReason(), e.getStatus()))
                .toList();
    }
}
