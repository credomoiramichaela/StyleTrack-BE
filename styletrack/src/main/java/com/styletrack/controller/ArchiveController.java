package com.styletrack.controller;

import com.styletrack.dto.ActivityLogDto;
import com.styletrack.dto.AppointmentDto;
import com.styletrack.dto.ArchiveDto;
import com.styletrack.dto.PageResponse;
import com.styletrack.dto.StylistDto;
import com.styletrack.dto.UserDto;
import com.styletrack.entity.User;
import com.styletrack.security.CurrentUser;
import com.styletrack.service.ArchiveService;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/** Super Admin's view of the backlog: records archived after the retention period. */
@Tag(name = "Archive")
@RestController
@RequestMapping("/api/archive")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")
public class ArchiveController {

    private final ArchiveService archiveService;
    private final CurrentUser currentUser;

    @GetMapping("/eligibility")
    public java.util.Map<String, Boolean> eligibility() {
        return java.util.Map.of("eligible", archiveService.hasEligibleRecords());
    }

    @GetMapping("/summary")
    public ArchiveDto.Summary summary() {
        return archiveService.summary();
    }

    @GetMapping("/sales")
    public PageResponse<AppointmentDto.Response> sales(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @PageableDefault(size = 20, sort = "startTime", direction = Sort.Direction.DESC) Pageable pageable) {
        return archiveService.sales(from, to, pageable);
    }

    @GetMapping("/staff")
    public List<UserDto.Response> staff() {
        return archiveService.staff();
    }

    @GetMapping("/stylists")
    public List<StylistDto.Response> stylists() {
        return archiveService.stylists();
    }

    @GetMapping("/activity-logs")
    public PageResponse<ActivityLogDto.Response> activityLogs(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @PageableDefault(size = 25, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return archiveService.activityLogs(from, to, pageable);
    }

    /** Runs manual archiving. */
    @PostMapping("/run")
    public ArchiveDto.RunResult run() {
        User me = currentUser.get();
        return archiveService.run(me.getId(), me.getFullName());
    }
}
