package com.styletrack.repository;

import com.styletrack.entity.CustomerArchiveRecord;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CustomerArchiveRecordRepository extends JpaRepository<CustomerArchiveRecord, Long> {

    Page<CustomerArchiveRecord> findByCustomerId(Long customerId, Pageable pageable);
}
