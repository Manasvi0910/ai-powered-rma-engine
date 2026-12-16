package com.ecommerce.rma.repository;

import com.ecommerce.rma.entity.DashboardEntryEntity;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Spring Data JPA repository backing the dashboard read-model (stand-out:
 * Database Persistence). {@code JpaRepository} supplies {@code save}, {@code findAll},
 * etc. with no implementation needed.
 */
public interface DashboardRepository extends JpaRepository<DashboardEntryEntity, String> {
}
