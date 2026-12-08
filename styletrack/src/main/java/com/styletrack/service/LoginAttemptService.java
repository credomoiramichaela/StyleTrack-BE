package com.styletrack.service;

import com.styletrack.config.AppProperties;
import com.styletrack.entity.ActivityLog;
import com.styletrack.entity.User;
import com.styletrack.exception.BusinessException;
import com.styletrack.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;

/** Failed-password lockout for Admin and Stylist logins. Super Admin and customers are not subject to it. */
@Service
@RequiredArgsConstructor
public class LoginAttemptService {

    private final UserRepository userRepository;
    private final AppProperties appProperties;
    private final ActivityLogService activityLogService;

    public void requireNotLocked(User user) {
        if (!user.getRole().locksOnFailedLogin() || user.getLockedUntil() == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        if (user.getLockedUntil().isAfter(now)) {
            long minutes = Math.max(1, Duration.between(now, user.getLockedUntil()).toMinutes() + 1);
            throw new BusinessException("Too many failed attempts. This account is locked for " + minutes
                    + " more minute(s), or the owner can unlock it.", HttpStatus.LOCKED);
        }
    }

    /** Counts a wrong password and returns true when that locks the account. */
    @Transactional
    public boolean recordFailure(Long userId) {
        User user = userRepository.findByIdForUpdate(userId).orElseThrow();
        if (!user.getRole().locksOnFailedLogin()) {
            return false;
        }
        if (user.getLockedUntil() != null) {
            if (user.getLockedUntil().isAfter(LocalDateTime.now())) {
                return true; // a parallel attempt already locked it; that lock must not be reset
            }
            // the previous lock ran out: this is the first attempt of a fresh round
            user.setLockedUntil(null);
            user.setFailedLoginAttempts(0);
        }
        user.setFailedLoginAttempts(user.getFailedLoginAttempts() + 1);
        AppProperties.Login login = appProperties.getLogin();
        if (user.getFailedLoginAttempts() < login.getMaxAttempts()) {
            return false;
        }
        user.setLockedUntil(LocalDateTime.now().plusMinutes(login.getLockMinutes()));
        activityLogService.record(user.getId(), user.getFullName(), ActivityLog.Action.ACCOUNT_LOCKED, "User",
                user.getId(), "Locked for " + login.getLockMinutes() + " minutes after "
                        + user.getFailedLoginAttempts() + " failed logins");
        return true;
    }

    @Transactional
    public void clear(Long userId) {
        User user = userRepository.findById(userId).orElseThrow();
        if (user.getFailedLoginAttempts() != 0 || user.getLockedUntil() != null) {
            user.setFailedLoginAttempts(0);
            user.setLockedUntil(null);
        }
    }
}
