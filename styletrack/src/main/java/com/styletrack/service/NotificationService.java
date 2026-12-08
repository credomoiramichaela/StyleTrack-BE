package com.styletrack.service;

import com.styletrack.dto.MeDto;
import com.styletrack.dto.PageResponse;
import com.styletrack.entity.Appointment;
import com.styletrack.entity.Customer;
import com.styletrack.entity.Notification;
import com.styletrack.entity.Stylist;
import com.styletrack.entity.User;
import com.styletrack.entity.enums.NotificationType;
import com.styletrack.entity.enums.Role;
import com.styletrack.exception.ResourceNotFoundException;
import com.styletrack.repository.NotificationRepository;
import com.styletrack.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * In-app notifications. Customers with a mobile-app account hear about their own bookings. In the back office,
 * Super Admin and Admin hear about customer activity across the salon, and a stylist only about bookings of theirs.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class NotificationService {

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("EEE, MMM d 'at' h:mm a", Locale.ENGLISH);

    private static final List<Role> DESK_ROLES = List.of(Role.SUPER_ADMIN, Role.ADMIN);

    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;
    private final org.springframework.context.ApplicationEventPublisher events;

    /** Tells the customer about a booking change. Customers without an app account are skipped. */
    @Transactional
    public void notifyBooking(Appointment appointment, NotificationType type, String title, String extra) {
        Customer customer = appointment.getCustomer();
        if (customer.getUser() == null) {
            return;
        }
        save(customer.getUser(), appointment, type, title, describe(appointment, extra));
        log.debug("Notification {} queued for customer {}", type, customer.getId());
    }

    /** Tells every active Super Admin and Admin. */
    @Transactional
    public void notifyDesk(Appointment appointment, NotificationType type, String title, String extra) {
        String message = appointment.getCustomer().getFullName() + ": " + describe(appointment, extra);
        userRepository.findByRoleInAndActiveTrue(DESK_ROLES)
                .forEach(user -> save(user, appointment, type, title, message));
    }

    /** Tells the stylist, when they have an active login. Passed in because a booking can change hands. */
    @Transactional
    public void notifyStylist(Stylist stylist, Appointment appointment, NotificationType type, String title) {
        User user = stylist.getUser();
        if (user != null && user.isActive()) {
            save(user, appointment, type, title, appointment.getCustomer().getFullName() + ": "
                    + describe(appointment, null));
        }
    }

    private static String describe(Appointment appointment, String extra) {
        return appointment.getService().getName() + " with " + appointment.getStylist().getFullName()
                + ", " + appointment.getStartTime().format(WHEN) + "." + (extra == null || extra.isBlank() ? "" : " " + extra);
    }

    private void save(User user, Appointment appointment, NotificationType type, String title, String message) {
        notificationRepository.save(Notification.builder()
                .user(user)
                .type(type)
                .title(title)
                .message(message.length() > 500 ? message.substring(0, 499) + "…" : message)
                .appointmentId(appointment.getId())
                .build());
        events.publishEvent(new PushNotificationService.Event(user.getId()));
    }

    public PageResponse<MeDto.NotificationResponse> list(Long userId, Pageable pageable) {
        return PageResponse.of(notificationRepository.findByUserId(userId, pageable).map(MeDto.NotificationResponse::from));
    }

    public long unreadCount(Long userId) {
        return notificationRepository.countByUserIdAndSeenFalse(userId);
    }

    @Transactional
    public void markSeen(Long userId, Long id) {
        Notification n = notificationRepository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Notification", id));
        n.setSeen(true);
    }

    @Transactional
    public void markAllSeen(Long userId) {
        notificationRepository.markAllSeen(userId);
    }
}
