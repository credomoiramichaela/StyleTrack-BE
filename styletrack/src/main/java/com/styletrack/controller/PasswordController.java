package com.styletrack.controller;

import com.styletrack.service.PasswordService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class PasswordController {

 private final PasswordService passwords;

 public record Request(
         String email,
         String code,
         String resetToken,
         String currentPassword,
         String newPassword
 ) {}

 @PostMapping("/forgot-password")
 public void forgot(@RequestBody Request request) {
  passwords.request(request.email());
 }

 @PostMapping("/verify-reset-otp")
 public Map<String, String> verifyOtp(
         @RequestBody Request request
 ) {
  String token = passwords.verifyOtp(
          request.email(),
          request.code()
  );

  return Map.of("resetToken", token);
 }

 @PostMapping("/reset-password")
 public void reset(@RequestBody Request request) {
  passwords.reset(
          request.email(),
          request.resetToken(),
          request.newPassword()
  );
 }

 @PostMapping("/change-password")
 public void change(@RequestBody Request request) {
  passwords.change(
          request.currentPassword(),
          request.newPassword()
  );
 }
}