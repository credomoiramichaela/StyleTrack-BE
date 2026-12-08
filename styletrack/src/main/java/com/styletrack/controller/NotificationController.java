package com.styletrack.controller;

import com.styletrack.dto.MeDto;
import com.styletrack.dto.PageResponse;
import com.styletrack.security.CurrentUser;
import com.styletrack.service.NotificationService;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The web app's notification bell. Each user only ever sees their own; customers use /api/me/notifications. */
@Tag(name = "Notifications (staff)")
@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','STYLIST')")
public class NotificationController {

    private final NotificationService notificationService;
    private final CurrentUser currentUser;

    @GetMapping
    public PageResponse<MeDto.NotificationResponse> list(
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return notificationService.list(currentUser.get().getId(), pageable);
    }

    @GetMapping("/unread-count")
    public MeDto.UnreadCount unreadCount() {
        return MeDto.UnreadCount.builder().unread(notificationService.unreadCount(currentUser.get().getId())).build();
    }

    @PutMapping("/{id}/seen")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markSeen(@PathVariable Long id) {
        notificationService.markSeen(currentUser.get().getId(), id);
    }

    @PutMapping("/seen-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markAllSeen() {
        notificationService.markAllSeen(currentUser.get().getId());
    }
}
