package com.ecommerce.rma.service;

import com.ecommerce.rma.event.ReturnApprovedEvent;
import com.ecommerce.rma.repository.DashboardRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link DashboardService}'s required in-memory {@code dashboardView}
 * read model — no Spring context, no embedded Kafka broker.
 *
 * <p>{@link DashboardRepository} is mocked here purely to isolate the map behavior
 * under test from the persistence extension; {@code onReturnApproved} still calls
 * {@code repository.save(...)} (verified below), but the map is what
 * {@code getDashboard()} actually reads from.
 */
@ExtendWith(MockitoExtension.class)
class DashboardServiceTest {

    @Mock
    private DashboardRepository repository;

    @Test
    void onReturnApproved_storesEventInMapKeyedByCustomerId() {
        when(repository.findAll()).thenReturn(List.of());
        DashboardService service = new DashboardService(repository);

        var event = new ReturnApprovedEvent("CUST-1", "electronics", "APPROVED: defective", "APPROVED");
        service.onReturnApproved(event);

        Collection<ReturnApprovedEvent> dashboard = service.getDashboard();
        assertEquals(1, dashboard.size());
        assertTrue(dashboard.contains(event));
        verify(repository).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void onReturnApproved_forExistingCustomer_replacesWithLatestEntry() {
        when(repository.findAll()).thenReturn(List.of());
        DashboardService service = new DashboardService(repository);

        service.onReturnApproved(new ReturnApprovedEvent("CUST-1", "electronics", "PENDING: ambiguous", "PENDING"));
        service.onReturnApproved(new ReturnApprovedEvent("CUST-1", "electronics", "APPROVED: defective", "APPROVED"));

        Collection<ReturnApprovedEvent> dashboard = service.getDashboard();
        assertEquals(1, dashboard.size(), "the map should hold one entry per customer, not append duplicates");

        ReturnApprovedEvent latest = dashboard.iterator().next();
        assertEquals("APPROVED", latest.status(), "the latest event for CUST-1 should have replaced the earlier one");
    }
}
