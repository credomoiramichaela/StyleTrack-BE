package com.styletrack.service;

import com.styletrack.dto.UserDto;
import com.styletrack.entity.ActivityLog;
import com.styletrack.entity.User;
import com.styletrack.entity.Stylist;
import com.styletrack.entity.enums.StylistType;
import com.styletrack.entity.enums.Role;
import com.styletrack.exception.BusinessException;
import com.styletrack.exception.ResourceNotFoundException;
import com.styletrack.repository.UserRepository;
import com.styletrack.repository.StylistRepository;
import com.styletrack.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class UserService {

    private final UserRepository userRepository;
    private final StylistRepository stylistRepository;
    private final PasswordEncoder passwordEncoder;
    private final CurrentUser currentUser;
    private final ActivityLogService activityLogService;

    public List<UserDto.Response> list() {
        // customers' app accounts are managed from the customer record, not here
        return userRepository.findAll().stream()
                .filter(u -> u.getRole() != Role.CUSTOMER && u.getArchivedAt() == null)
                .sorted(java.util.Comparator.comparing(User::getFullName, String.CASE_INSENSITIVE_ORDER).thenComparing(User::getId))
                .map(this::response).toList();
    }

    public UserDto.Response get(Long id) {
        return response(find(id));
    }

    @Transactional
    public UserDto.Response create(UserDto.CreateRequest r) {
        if (r.getRole() != Role.ADMIN && r.getRole() != Role.SUPER_ADMIN) {
            throw new BusinessException("Only Admin and Super Admin accounts can be created in Team Logins");
        }
        lockOwnerAccounts();
        requireEmail(r.getEmail());
        if (userRepository.existsByUsername(r.getUsername().trim())) {
            throw new BusinessException("Username already exists", HttpStatus.CONFLICT);
        }
        User user = User.builder()
                .username(r.getUsername().trim())
                .password(passwordEncoder.encode(r.getPassword()))
                .fullName(r.getFullName())
                .email(r.getEmail())
                .phone(r.getPhone())
                .role(r.getRole())
                .build();
        User saved = userRepository.save(user);
        if (Boolean.TRUE.equals(r.getHairstylist())) createProfile(saved, r.getSpecialization());
        activityLogService.record(ActivityLog.Action.USER_CREATED, "User", saved.getId(),
                "Created '" + saved.getUsername() + "' with role " + saved.getRole());
        return response(saved);
    }

    @Transactional
    public UserDto.Response update(Long id, UserDto.UpdateRequest r) {
        lockOwnerAccounts();
        User user = find(id);
        User me = currentUser.get();
        if (me.getId().equals(user.getId()) && (!r.getActive() || r.getRole() != user.getRole())) {
            throw new BusinessException("You cannot deactivate or change the role of your own account");
        }
        if (r.getRole() != user.getRole()) {
            throw new BusinessException("Assigned roles cannot be changed");
        }
        if (!r.getActive()) protectLastOwner(user);
        if (r.getRole() != Role.CUSTOMER && r.getActive()
                && !(user.getRole() == Role.STYLIST && !user.isActive()
                && java.util.Objects.equals(user.getEmail(), r.getEmail()))) {
            requireEmail(r.getEmail());
        }
        Role previousRole = user.getRole();
        user.setFullName(r.getFullName());
        user.setEmail(r.getEmail());
        user.setPhone(r.getPhone());
        user.setRole(r.getRole());
        syncStylistStatus(user, r.getActive());
        user.setActive(r.getActive());
        if (r.getActive()) {
            user.setArchivedAt(null);
        }
        if (previousRole != r.getRole()) {
            activityLogService.record(ActivityLog.Action.ROLE_CHANGED, "User", user.getId(),
                    "Role changed from " + previousRole + " to " + r.getRole());
        } else {
            activityLogService.record(ActivityLog.Action.USER_UPDATED, "User", user.getId(),
                    "Updated '" + user.getUsername() + "'");
        }
        return response(user);
    }

    @Transactional
    public void deactivate(Long id) {
        lockOwnerAccounts();
        User user = find(id);
        protectLastOwner(user);
        if (currentUser.get().getId().equals(user.getId())) {
            throw new BusinessException("You cannot deactivate your own account");
        }
        syncStylistStatus(user, false);
        user.setActive(false);
        activityLogService.record(ActivityLog.Action.USER_DEACTIVATED, "User", user.getId(),
                "Deactivated '" + user.getUsername() + "'");
    }

    /** Lets a locked-out Admin or Stylist back in before the lock runs out. */
    @Transactional
    public UserDto.Response unlock(Long id) {
        User user = find(id);
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
        activityLogService.record(ActivityLog.Action.ACCOUNT_UNLOCKED, "User", user.getId(),
                "Unlocked '" + user.getUsername() + "'");
        return response(user);
    }

    private void syncStylistStatus(User user, boolean active) {
        if (user.getRole() != Role.STYLIST) {
            stylistRepository.findByUserId(user.getId()).ifPresent(profile -> {
                var locked = stylistRepository.findByIdForUpdate(profile.getId()).orElseThrow();
                if (!active) locked.setActive(false);
            });
            return;
        }
        var linked = stylistRepository.findByUserId(user.getId());
        if (linked.isEmpty()) {
            if (active) throw new BusinessException("A linked stylist profile is required before reactivation");
            return;
        }
        var stylist = stylistRepository.findByIdForUpdate(linked.get().getId())
                .orElseThrow(() -> new ResourceNotFoundException("Stylist", linked.get().getId()));
        stylist.setActive(active);
        if (active) stylist.setArchivedAt(null);
    }

    private UserDto.Response response(User user) {
        var result = UserDto.Response.from(user);
        stylistRepository.findByUserId(user.getId()).ifPresent(p -> result.setStylistId(p.getId()));
        return result;
    }

    @Transactional
    public UserDto.Response enableHairstylist(Long id) {
        lockOwnerAccounts();
        User user = userRepository.findByIdForUpdate(id).orElseThrow(() -> new ResourceNotFoundException("User", id));
        if (!user.isActive() || (user.getRole() != Role.ADMIN && user.getRole() != Role.SUPER_ADMIN))
            throw new BusinessException("An active administrative account is required");
        if (stylistRepository.findByUserId(id).isEmpty()) createProfile(user, null);
        return response(user);
    }

    private void createProfile(User user, String specialization) {
        stylistRepository.save(Stylist.builder().user(user).fullName(user.getFullName())
                .email(user.getEmail()).phone(user.getPhone()).specialization(specialization)
                .stylistType(StylistType.IN_HOUSE).active(true).build());
    }

    private void protectLastOwner(User user) {
        if (user.isActive() && user.getRole() == Role.SUPER_ADMIN &&
                !userRepository.existsByRoleAndActiveTrueAndIdNot(Role.SUPER_ADMIN, user.getId()))
            throw new BusinessException("The last active Super Admin cannot be deactivated");
    }

    private void lockOwnerAccounts() {
        userRepository.lockAccountsByRole(Role.SUPER_ADMIN);
    }

    private static void requireEmail(String email) {
        if (!StringUtils.hasText(email)) {
            throw new BusinessException("An email address is required, because login codes are sent to it");
        }
    }

    private User find(Long id) {
        return userRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("User", id));
    }
}
