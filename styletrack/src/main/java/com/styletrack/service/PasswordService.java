package com.styletrack.service;

import com.styletrack.entity.User;
import com.styletrack.repository.UserRepository;
import com.styletrack.security.CurrentUser;
import com.styletrack.exception.BusinessException;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDateTime;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

@Service
@RequiredArgsConstructor
public class PasswordService {

    private final UserRepository users;
    private final CurrentUser current;
    private final PasswordEncoder encoder;
    private final EmailService email;

    private final SecureRandom random =
            new SecureRandom();

    private static final int OTP_EXPIRATION_MINUTES = 10;
    private static final int RESET_EXPIRATION_MINUTES = 10;
    private static final int RESEND_SECONDS = 60;
    private static final int MAX_ATTEMPTS = 5;

    private User find(String address) {

        if (address == null ||
                address.length() > 120) {
            return null;
        }

        List<User> matches =
                users.findByEmailIgnoreCase(
                        address.trim()
                );

        if (matches.size() != 1 ||
                !matches.get(0).isActive()) {
            return null;
        }

        User user = users.findByIdForUpdate(
                matches.get(0).getId()
        ).orElse(null);

        if (user == null || !user.isActive()) {
            return null;
        }

        return user;
    }

    // STEP 1: SEND PASSWORD RESET OTP

    @Transactional
    public void request(String address) {

        User user = find(address);

        if (user == null) {
            return;
        }

        LocalDateTime now = LocalDateTime.now();

        if (user.getResetSentAt() != null &&
                user.getResetSentAt()
                        .plusSeconds(RESEND_SECONDS)
                        .isAfter(now)) {
            return;
        }

        String code = String.format(
                Locale.ROOT,
                "%06d",
                random.nextInt(1_000_000)
        );

        user.setResetCodeHash(
                "OTP:" + encoder.encode(code)
        );

        user.setResetExpiresAt(
                now.plusMinutes(
                        OTP_EXPIRATION_MINUTES
                )
        );

        user.setResetSentAt(now);
        user.setResetAttempts(0);

        email.sendPasswordReset(
                user.getEmail(),
                code
        );
    }

    // STEP 2: VERIFY SIX-DIGIT OTP

    @Transactional(
            noRollbackFor = BusinessException.class
    )
    public String verifyOtp(
            String address,
            String code
    ) {

        User user = find(address);

        validateResetRequest(user, "OTP:");

        user.setResetAttempts(
                user.getResetAttempts() + 1
        );

        String storedHash =
                user.getResetCodeHash()
                        .substring(4);

        if (code == null ||
                !code.matches("[0-9]{6}") ||
                !encoder.matches(code, storedHash)) {

            throw new BusinessException(
                    "Invalid or expired verification code"
            );
        }

        // Generate secure temporary reset token

        byte[] bytes = new byte[32];
        random.nextBytes(bytes);

        String resetToken = Base64
                .getUrlEncoder()
                .withoutPadding()
                .encodeToString(bytes);

        // Replace OTP with hashed reset token.
        // The verified OTP cannot be reused.

        user.setResetCodeHash(
                "TOKEN:" + encoder.encode(resetToken)
        );

        user.setResetExpiresAt(
                LocalDateTime.now()
                        .plusMinutes(
                                RESET_EXPIRATION_MINUTES
                        )
        );

        user.setResetAttempts(0);

        return resetToken;
    }

    // STEP 3: SAVE NEW PASSWORD

    @Transactional(
            noRollbackFor = BusinessException.class
    )
    public void reset(
            String address,
            String resetToken,
            String password
    ) {

        validatePassword(password);

        User user = find(address);

        validateResetRequest(user, "TOKEN:");

        user.setResetAttempts(
                user.getResetAttempts() + 1
        );

        String storedHash =
                user.getResetCodeHash()
                        .substring(6);

        if (resetToken == null ||
                !resetToken.matches(
                        "[A-Za-z0-9_-]{43}"
                ) ||
                !encoder.matches(
                        resetToken,
                        storedHash
                )) {

            throw new BusinessException(
                    "Invalid or expired reset session. "
                            + "Please request a new code."
            );
        }

        updatePassword(user, password);
    }

    // CHANGE PASSWORD FOR LOGGED-IN USERS
    @Transactional
    public void change(
            String currentPassword,
            String newPassword
    ) {

        validatePassword(newPassword);

        User user = users.findByIdForUpdate(
                current.get().getId()
        ).orElseThrow();

        if (!user.isActive() ||
                currentPassword == null ||
                !encoder.matches(
                        currentPassword,
                        user.getPassword()
                )) {

            throw new BusinessException(
                    "Current password is incorrect"
            );
        }

        updatePassword(user, newPassword);
    }

    // VALIDATE OTP OR RESET TOKEN SESSION
    private void validateResetRequest(
            User user,
            String prefix
    ) {

        if (user == null ||
                user.getResetCodeHash() == null ||
                !user.getResetCodeHash()
                        .startsWith(prefix) ||
                user.getResetExpiresAt() == null ||
                !user.getResetExpiresAt()
                        .isAfter(LocalDateTime.now()) ||
                user.getResetAttempts() == null ||
                user.getResetAttempts() >= MAX_ATTEMPTS) {

            throw new BusinessException(
                    "Invalid or expired reset request. "
                            + "Please request a new code."
            );
        }
    }

    // UPDATE PASSWORD AND CLEAR RESET SESSION
    private void updatePassword(
            User user,
            String password
    ) {

        user.setPassword(
                encoder.encode(password)
        );
        user.setResetCodeHash(null);
        user.setResetExpiresAt(null);
        user.setResetSentAt(null);
        user.setResetAttempts(0);
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
    }

    // PASSWORD VALIDATION
    private void validatePassword(String password) {

        if (password == null ||
                password.length() < 12 ||
                password.getBytes(
                        StandardCharsets.UTF_8
                ).length > 72) {

            throw new BusinessException(
                    "Use at least 12 characters "
                            + "and at most 72 UTF-8 bytes"
            );
        }
    }
}