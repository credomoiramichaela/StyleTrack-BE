package com.styletrack.service;

import com.styletrack.dto.AppointmentDto;
import com.styletrack.dto.CustomerDto;
import com.styletrack.dto.PageResponse;
import com.styletrack.entity.ActivityLog;
import com.styletrack.entity.Customer;
import com.styletrack.entity.CustomerArchiveRecord;
import com.styletrack.entity.User;
import com.styletrack.entity.enums.Role;
import com.styletrack.exception.BusinessException;
import com.styletrack.repository.UserRepository;
import com.styletrack.util.PhoneUtil;
import com.styletrack.exception.ResourceNotFoundException;
import com.styletrack.repository.AppointmentRepository;
import com.styletrack.repository.CustomerArchiveRecordRepository;
import com.styletrack.repository.CustomerRepository;
import com.styletrack.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CustomerService {

    private final CustomerRepository customerRepository;
    private final AppointmentRepository appointmentRepository;
    private final LoyaltyService loyaltyService;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final CustomerArchiveRecordRepository archiveRecordRepository;
    private final ActivityLogService activityLogService;
    private final CurrentUser currentUser;

    public PageResponse<CustomerDto.Response> search(String q, String kind, Pageable pageable) {
        String term = q == null ? "" : q.trim();
        return PageResponse.of(customerRepository.search(term, true, kind, pageable).map(this::toResponse));
    }

    /** Deleted customers. */
    public PageResponse<CustomerDto.Response> searchArchived(String q, Pageable pageable) {
        String term = q == null ? "" : q.trim();
        return PageResponse.of(customerRepository.search(term, false, "", pageable).map(this::toResponse));
    }

    /** Who deleted or restored customers, and when; for one customer when an id is given. */
    public PageResponse<CustomerDto.ArchiveRecordResponse> archiveRecords(Long customerId, Pageable pageable) {
        var records = customerId == null ? archiveRecordRepository.findAll(pageable)
                : archiveRecordRepository.findByCustomerId(customerId, pageable);
        return PageResponse.of(records.map(CustomerDto.ArchiveRecordResponse::from));
    }

    public CustomerDto.Response get(Long id) {
        return toResponse(find(id));
    }

    @Transactional
    public CustomerDto.Response create(CustomerDto.Request r) {
        Customer customer = Customer.builder().build();
        apply(customer, r);
        Customer saved = customerRepository.save(customer);
        activityLogService.record(ActivityLog.Action.USER_CREATED, "Customer", saved.getId(), "Customer profile created: " + saved.getFullName());
        return toResponse(saved);
    }

    @Transactional
    public CustomerDto.Response update(Long id, CustomerDto.Request r) {
        Customer customer = find(id);
        apply(customer, r);
        activityLogService.record(ActivityLog.Action.USER_UPDATED, "Customer", id, "Customer profile updated: " + customer.getFullName());
        return toResponse(customer);
    }

    /**
     * Customers are never hard-deleted so their history and loyalty ledger stay intact: deleting moves them to the
     * archive, signs out their app login and leaves a backtrack record.
     */
    @Transactional
    public void archive(Long id, String reason) {
        Customer customer = find(id);
        LocalDateTime now = LocalDateTime.now();
        int count = appointmentRepository.archiveCustomerHistory(id, now.minusYears(1), now,
                java.util.List.of(com.styletrack.entity.enums.AppointmentStatus.COMPLETED,
                    com.styletrack.entity.enums.AppointmentStatus.CANCELLED,
                    com.styletrack.entity.enums.AppointmentStatus.REJECTED));
        if (count == 0) throw new BusinessException("No eligible customer history older than one year.");
        recordArchiveChange(customer, CustomerArchiveRecord.Action.ARCHIVED, count + " appointment records",
                ActivityLog.Action.CUSTOMER_ARCHIVED);
    }

    @Transactional
    public CustomerDto.Response restore(Long id) {
        Customer customer = find(id);
        if (!customer.isActive() && customer.getArchivedAt() != null) {
            customer.setActive(true);
            customer.setArchivedAt(null);
            if (customer.getUser() != null) customer.getUser().setActive(true);
            recordArchiveChange(customer, CustomerArchiveRecord.Action.RESTORED,
                    "Legacy archived profile recovered", ActivityLog.Action.CUSTOMER_RESTORED);
            return toResponse(customer);
        }
        int count = appointmentRepository.restoreCustomerHistory(id);
        if (count == 0) throw new BusinessException("No restorable customer history.");
        recordArchiveChange(customer, CustomerArchiveRecord.Action.RESTORED, count + " appointment records",
                ActivityLog.Action.CUSTOMER_RESTORED);
        return toResponse(find(id));
    }

    private void recordArchiveChange(Customer customer, CustomerArchiveRecord.Action action, String reason,
                                     ActivityLog.Action logAction) {
        User me = currentUser.get();
        archiveRecordRepository.save(CustomerArchiveRecord.builder()
                .customerId(customer.getId())
                .action(action)
                .performedByUserId(me.getId())
                .performedByName(me.getFullName())
                .reason(reason)
                .customerName(customer.getFullName())
                .customerPhone(customer.getPhone())
                .customerEmail(customer.getEmail())
                .loyaltyPoints(customer.getLoyaltyPoints())
                .completedVisits(customer.getCompletedVisits())
                .build());
        activityLogService.record(logAction, "Customer", customer.getId(),
                customer.getFullName() + (reason == null ? "" : ": " + reason));
    }

    /** Full booking history for a customer (all statuses, newest first). */
    public PageResponse<AppointmentDto.Response> history(Long customerId, Pageable pageable) {
        find(customerId);
        return PageResponse.of(appointmentRepository.findByCustomerId(customerId, pageable)
                .map(AppointmentDto.Response::from));
    }

    /** Gives an existing customer a mobile-app login (their mobile number) with a starting password. */
    @Transactional
    public CustomerDto.AppAccountResponse createAppAccount(Long id, CustomerDto.AppAccountRequest r) {
        Customer customer = find(id);
        if (customer.getUser() != null) {
            throw new BusinessException("This customer already has an app login", HttpStatus.CONFLICT);
        }
        String phone = PhoneUtil.normalize(customer.getPhone());
        if (!PhoneUtil.isValid(phone)) {
            throw new BusinessException("Add a valid mobile number to the customer first");
        }
        if (userRepository.existsByUsername(phone) || customerRepository.existsByPhoneAndUserIsNotNull(phone)) {
            throw new BusinessException("Another account already uses this mobile number", HttpStatus.CONFLICT);
        }
        User user = userRepository.save(User.builder()
                .username(phone)
                .password(passwordEncoder.encode(r.getPassword()))
                .fullName(customer.getFullName())
                .email(customer.getEmail())
                .phone(phone)
                .role(Role.CUSTOMER)
                .build());
        customer.setPhone(phone);
        customer.setUser(user);
        return CustomerDto.AppAccountResponse.builder().username(phone).build();
    }

    private CustomerDto.Response toResponse(Customer c) {
        CustomerDto.Response response = CustomerDto.Response.from(c);
        response.setTier(loyaltyService.tierFor(c.getCompletedVisits()));
        response.setArchiveEligible(c.isActive() && appointmentRepository.countEligibleCustomerHistory(c.getId(), LocalDateTime.now().minusYears(1), java.util.List.of(com.styletrack.entity.enums.AppointmentStatus.COMPLETED, com.styletrack.entity.enums.AppointmentStatus.CANCELLED, com.styletrack.entity.enums.AppointmentStatus.REJECTED)) > 0);
        response.setHistoryRestorable(appointmentRepository.countRestorableCustomerHistory(c.getId()) > 0);
        return response;
    }

    private Customer find(Long id) {
        return customerRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Customer", id));
    }

    private void apply(Customer c, CustomerDto.Request r) {
        c.setFullName(r.getFullName().trim());
        String phone = PhoneUtil.normalize(r.getPhone());
        // customers with an app login sign in with their number, so it cannot be changed from here
        if (c.getUser() == null) {
            c.setPhone(PhoneUtil.isValid(phone) ? phone : r.getPhone().trim());
        }
        c.setEmail(r.getEmail());
        c.setAddress(r.getAddress());
        c.setBirthDate(r.getBirthDate());
        c.setNotes(r.getNotes());
    }
}
