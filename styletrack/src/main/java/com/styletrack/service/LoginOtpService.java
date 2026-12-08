package com.styletrack.service;

import com.styletrack.config.AppProperties;
import com.styletrack.dto.AuthDto;
import com.styletrack.entity.ActivityLog;
import com.styletrack.entity.LoginOtp;
import com.styletrack.entity.User;
import com.styletrack.exception.BusinessException;
import com.styletrack.repository.LoginOtpRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Emailed one-time codes, the second step of a back-office login. A code that is guessed wrong too many times is
 * thrown away, for every role: the user signs in again, the account itself is not locked.
 */
@Service
@RequiredArgsConstructor
public class LoginOtpService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final LoginOtpRepository otpRepository;
    private final PasswordEncoder passwordEncoder;
    private final EmailService emailService;
    private final ActivityLogService activityLogService;
    private final AppProperties appProperties;

    /** Replaces any earlier code for this user and emails a new one. */
    @Transactional
    public AuthDto.LoginResponse issue(User user) {
        if (!StringUtils.hasText(user.getEmail())) {
            throw new BusinessException("No email address is on file for this account, so a login code cannot be "
                    + "sent. Ask the owner to add one.", HttpStatus.FORBIDDEN);
        }
        otpRepository.deleteAllForUser(user.getId());
        String code = newCode();
        LocalDateTime now = LocalDateTime.now();
        LoginOtp otp = otpRepository.save(LoginOtp.builder()
                .challengeId(UUID.randomUUID().toString())
                .user(user)
                .codeHash(passwordEncoder.encode(code))
                .expiresAt(now.plusMinutes(appProperties.getOtp().getExpiryMinutes()))
                .lastSentAt(now)
                .build());
        send(user, code);
        return challenge(otp);
    }

    @Transactional
    public AuthDto.LoginResponse resend(String challengeId) {
        LoginOtp otp = find(challengeId);
        LocalDateTime now = LocalDateTime.now();
        if (otp.getLastSentAt().plusSeconds(appProperties.getOtp().getResendCooldownSeconds()).isAfter(now)) {
            throw new BusinessException("Please wait a moment before asking for another code",
                    HttpStatus.TOO_MANY_REQUESTS);
        }
        String code = newCode();
        otp.setCodeHash(passwordEncoder.encode(code));
        otp.setExpiresAt(now.plusMinutes(appProperties.getOtp().getExpiryMinutes()));
        otp.setLastSentAt(now);
        otp.setAttempts(0);
        send(otp.getUser(), code);
        return challenge(otp);
    }

    /** Uses up the code and returns its user. A wrong guess must stay counted, hence no rollback on refusal. */
    @Transactional(noRollbackFor = BusinessException.class)
    public User verify(String challengeId, String code) {
        LoginOtp otp = find(challengeId);
        User user = otp.getUser();
        if (passwordEncoder.matches(code, otp.getCodeHash())) {
            otpRepository.delete(otp);
            return user;
        }
        otp.setAttempts(otp.getAttempts() + 1);
        activityLogService.record(user.getId(), user.getFullName(), ActivityLog.Action.OTP_FAILED, "User",
                user.getId(), "Wrong login code (attempt " + otp.getAttempts() + ")");
        if (otp.getAttempts() >= appProperties.getOtp().getMaxAttempts()) {
            otpRepository.delete(otp);
            throw new BusinessException("Too many wrong codes. Please sign in again.", HttpStatus.UNAUTHORIZED);
        }
        throw new BusinessException("That code is not correct", HttpStatus.UNAUTHORIZED);
    }

    private LoginOtp find(String challengeId) {
        return otpRepository.lockByChallengeId(challengeId)
                .filter(o -> o.getExpiresAt().isAfter(LocalDateTime.now()))
                .orElseThrow(() -> new BusinessException("This login code has expired. Please sign in again.",
                        HttpStatus.UNAUTHORIZED));
    }

    private void send(User user, String code) {
        emailService.sendLoginOtp(user.getEmail(), user.getFullName(), code, appProperties.getOtp().getExpiryMinutes());
        activityLogService.record(user.getId(), user.getFullName(), ActivityLog.Action.OTP_SENT, "User",
                user.getId(), null);
    }

    private AuthDto.LoginResponse challenge(LoginOtp otp) {
        return AuthDto.LoginResponse.builder()
                .otpRequired(true)
                .challengeId(otp.getChallengeId())
                .otpSentTo(mask(otp.getUser().getEmail()))
                .otpExpiresInSeconds(appProperties.getOtp().getExpiryMinutes() * 60L)
                .build();
    }

    private static String newCode() {
        return String.format("%06d", RANDOM.nextInt(1_000_000));
    }

    /** j***@example.com */
    private static String mask(String email) {
        int at = email.indexOf('@');
        return at <= 0 ? "***" : email.charAt(0) + "***" + email.substring(at);
    }
}
