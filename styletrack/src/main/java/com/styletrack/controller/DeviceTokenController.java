package com.styletrack.controller;
import com.styletrack.entity.DeviceToken;
import com.styletrack.repository.DeviceTokenRepository;
import com.styletrack.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
@RestController @RequestMapping("/api/device-tokens") @RequiredArgsConstructor
public class DeviceTokenController {
 private final DeviceTokenRepository repository; private final CurrentUser currentUser;
 public record Request(@NotBlank @Size(max=512) String token) {}
 @PostMapping @Transactional public void register(@Valid @RequestBody Request request) {
  DeviceToken d=new DeviceToken(); d.setToken(request.token()); d.setUserId(currentUser.get().getId()); repository.save(d);
 }
 @PostMapping("/remove") @Transactional public void remove(@Valid @RequestBody Request request) { repository.deleteByTokenAndUserId(request.token(),currentUser.get().getId()); }
}
