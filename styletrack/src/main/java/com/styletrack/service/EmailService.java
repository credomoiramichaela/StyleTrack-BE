package com.styletrack.service;

import com.styletrack.config.AppProperties;
import com.styletrack.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Slf4j
@Service
@RequiredArgsConstructor
public class EmailService {

    private final ObjectProvider<JavaMailSender> mailSender;
    private final AppProperties appProperties;

    /** Without SMTP settings the code is only logged when mail.log-otp allows it (local development). */
    public void sendLoginOtp(String to, String fullName, String code, int expiryMinutes) {
        AppProperties.Mail mail = appProperties.getMail();
        if (!StringUtils.hasText(mail.getHost())) {
            if (mail.isLogOtp()) {
                log.warn("SMTP is not configured. Login code for {}: {}", to, code);
                return;
            }
            log.error("Cannot send a login code: MAIL_HOST is not set");
            throw unavailable();
        }
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(mail.getFrom());
        message.setTo(to);
        message.setSubject("Your StyleTrack login code");
        message.setText("Hi " + fullName + ",\n\n"
                + "Your StyleTrack login code is " + code + ". It expires in " + expiryMinutes + " minutes.\n\n"
                + "If you did not try to sign in, someone may know your password. "
                + "Please tell the salon owner and change it.\n");
        try {
            mailSender.getObject().send(message);
        } catch (MailException e) {
            log.error("Could not send a login code: {}", e.getMessage());
            throw unavailable();
        }
    }

    public void sendPasswordReset(String to, String code) {
        AppProperties.Mail mail = appProperties.getMail();
        if (!StringUtils.hasText(mail.getHost())) throw unavailable();
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(mail.getFrom()); message.setTo(to);
        message.setSubject("StyleTrack password reset");
        message.setText("Your password reset code is " + code + ". It expires in 10 minutes. Ignore this email if you did not request it.");
        try { mailSender.getObject().send(message); } catch (MailException e) { throw unavailable(); }
    }
    private static BusinessException unavailable() {
        return new BusinessException("The login code could not be emailed. Please try again shortly.",
                HttpStatus.SERVICE_UNAVAILABLE);
    }
}
