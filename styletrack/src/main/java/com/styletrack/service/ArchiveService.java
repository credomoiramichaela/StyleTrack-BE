package com.styletrack.service;

import com.styletrack.config.AppProperties;
import com.styletrack.dto.ActivityLogDto;
import com.styletrack.dto.AppointmentDto;
import com.styletrack.dto.ArchiveDto;
import com.styletrack.dto.PageResponse;
import com.styletrack.dto.StylistDto;
import com.styletrack.dto.UserDto;
import com.styletrack.entity.ActivityLog;
import com.styletrack.entity.enums.AppointmentStatus;
import com.styletrack.entity.enums.Role;
import com.styletrack.repository.ActivityLogRepository;
import com.styletrack.repository.ActivityLogSpecs;
import com.styletrack.repository.AppointmentRepository;
import com.styletrack.repository.AppointmentSpecs;
import com.styletrack.repository.CustomerRepository;
import com.styletrack.repository.StylistRepository;
import com.styletrack.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Moves finished records past the retention period into the backlog: they drop out of day-to-day lists but are
 * never deleted, and sales reports for an old date range still count them. Open work is left alone: unpaid
 * services, unfinished bookings, active staff and the Super Admin are never archived. Treatment records and the
 * loyalty ledger stay live because they still matter to the customer's next visit.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ArchiveService {

    private static final List<AppointmentStatus> FINISHED =
            List.of(AppointmentStatus.COMPLETED, AppointmentStatus.REJECTED, AppointmentStatus.CANCELLED);
    private static final List<Role> STAFF_ROLES = List.of(Role.ADMIN, Role.STYLIST);

    private final AppointmentRepository appointmentRepository;
    private final UserRepository userRepository;
    private final StylistRepository stylistRepository;
    private final CustomerRepository customerRepository;
    private final ActivityLogRepository activityLogRepository;
    private final ActivityLogService activityLogService;
    private final AppProperties appProperties;

    /** Safe to run at any time: already archived records are not touched again. */
    @Transactional
    public ArchiveDto.RunResult run(Long actorUserId, String actorName) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime cutoff = cutoff(now);
        int sales = appointmentRepository.archiveFinishedBefore(cutoff, now, FINISHED);
        int staff = userRepository.archiveInactiveBefore(cutoff, now, STAFF_ROLES);
        int stylists = stylistRepository.archiveInactiveBefore(cutoff, now);
        int logs = activityLogRepository.archiveBefore(cutoff, now);
        if (sales + staff + stylists + logs > 0) {
            String summary = "Archived records older than " + cutoff.toLocalDate() + ": " + sales + " sales, "
                    + staff + " staff, " + stylists + " stylists, " + logs + " activity logs";
            log.info(summary);
            activityLogService.record(actorUserId, actorName, ActivityLog.Action.DATA_ARCHIVED, "Archive", null,
                    summary);
        }
        return ArchiveDto.RunResult.builder()
                .cutoff(cutoff.toLocalDate())
                .sales(sales)
                .staff(staff)
                .stylists(stylists)
                .activityLogs(logs)
                .build();
    }

    public boolean hasEligibleRecords() {
        LocalDateTime cutoff = cutoff(LocalDateTime.now());
        return appointmentRepository.countEligibleFinished(cutoff, FINISHED) > 0
                || userRepository.countEligibleInactive(cutoff, STAFF_ROLES) > 0
                || stylistRepository.countEligibleInactive(cutoff) > 0
                || activityLogRepository.countEligibleBefore(cutoff) > 0;
    }

    public ArchiveDto.Summary summary() {
        return ArchiveDto.Summary.builder()
                .retentionMonths(12)
                .cutoff(cutoff(LocalDateTime.now()).toLocalDate())
                .sales(appointmentRepository.countByArchivedAtIsNotNull())
                .staff(userRepository.countByArchivedAtIsNotNull())
                .stylists(stylistRepository.countByArchivedAtIsNotNull())
                .activityLogs(activityLogRepository.countByArchivedAtIsNotNull())
                .customers(customerRepository.countByActiveFalse())
                .build();
    }

    public PageResponse<AppointmentDto.Response> sales(LocalDate from, LocalDate to, Pageable pageable) {
        var spec = AppointmentSpecs.filter(null, null, null, null,
                        from == null ? null : from.atStartOfDay(),
                        to == null ? null : to.plusDays(1).atStartOfDay())
                .and(AppointmentSpecs.archived());
        return PageResponse.of(appointmentRepository.findAll(spec, pageable).map(AppointmentDto.Response::from));
    }

    public List<UserDto.Response> staff() {
        return userRepository.findByArchivedAtIsNotNullOrderByFullNameAsc().stream()
                .map(UserDto.Response::from).toList();
    }

    public List<StylistDto.Response> stylists() {
        return stylistRepository.findByArchivedAtIsNotNullOrderByFullNameAsc().stream()
                .map(StylistDto.Response::from).toList();
    }

    public PageResponse<ActivityLogDto.Response> activityLogs(LocalDate from, LocalDate to, Pageable pageable) {
        var spec = ActivityLogSpecs.filter(null, null,
                from == null ? null : from.atStartOfDay(),
                to == null ? null : to.plusDays(1).atStartOfDay(), true);
        return PageResponse.of(activityLogRepository.findAll(spec, pageable).map(ActivityLogDto.Response::from));
    }

    private LocalDateTime cutoff(LocalDateTime now) {
        return now.minusMonths(12);
    }
}
