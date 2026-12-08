package com.styletrack.repository;

import com.styletrack.entity.ActivityLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;

public interface ActivityLogRepository
        extends JpaRepository<ActivityLog, Long>, JpaSpecificationExecutor<ActivityLog> {

    long countByArchivedAtIsNotNull();

    @Modifying(clearAutomatically = true)
    @Query("update ActivityLog a set a.archivedAt = :now where a.archivedAt is null and a.createdAt < :cutoff")
    int archiveBefore(@Param("cutoff") LocalDateTime cutoff, @Param("now") LocalDateTime now);
    @Query("""
        select count(a) from ActivityLog a where a.archivedAt is null and a.createdAt < :cutoff
        """)
    long countEligibleBefore(@Param("cutoff") LocalDateTime cutoff);
}
