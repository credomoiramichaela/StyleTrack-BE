package com.styletrack.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

public final class ArchiveDto {

    private ArchiveDto() {
    }

    /** What is currently in the backlog. */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Summary {
        private int retentionMonths;
        /** Finished records older than this date are archived. */
        private LocalDate cutoff;
        private long sales;
        private long staff;
        private long stylists;
        private long activityLogs;
        /** Deleted customers; listed at /api/customers/archived. */
        private long customers;
    }

    /** How many records one archive run moved. */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RunResult {
        private LocalDate cutoff;
        private int sales;
        private int staff;
        private int stylists;
        private int activityLogs;
    }
}
