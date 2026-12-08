package com.styletrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.styletrack.config.AppProperties;
import com.styletrack.dto.AppointmentDto;
import com.styletrack.dto.OnlinePaymentDto;
import com.styletrack.entity.Appointment;
import com.styletrack.entity.Customer;
import com.styletrack.entity.OnlinePayment;
import com.styletrack.entity.enums.AppointmentStatus;
import com.styletrack.entity.enums.AppointmentType;
import com.styletrack.entity.enums.StylistType;
import com.styletrack.entity.enums.Role;
import com.styletrack.entity.enums.NotificationType;
import com.styletrack.entity.enums.OnlinePaymentStatus;
import com.styletrack.entity.enums.PaymentStatus;
import com.styletrack.exception.BusinessException;
import com.styletrack.exception.ResourceNotFoundException;
import com.styletrack.payment.PayMongoClient;
import com.styletrack.repository.AppointmentRepository;
import com.styletrack.repository.CustomerRepository;
import com.styletrack.repository.OnlinePaymentRepository;
import com.styletrack.security.CurrentUser;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Online payment of a booking through PayMongo (GCash or QR Ph).
 * <p>
 * The customer never tells us a payment succeeded: we only believe PayMongo. A webhook or the app's status
 * check triggers {@link #settle(String)}, which asks PayMongo for the payment intent and only then marks the
 * booking paid. Starting a payment holds the appointment lock through provider initiation to serialize payment attempts.
 */
@Slf4j
@Service
public class OnlinePaymentService {

    private static final long MIN_CENTAVOS = 100;
    private static final long GCASH_MAX_CENTAVOS = 10_000_000;
    private static final Duration GCASH_VALIDITY = Duration.ofHours(4);
    private static final Duration RECHECK_AFTER = Duration.ofSeconds(3);

    private final PayMongoClient payMongo;
    private final OnlinePaymentRepository paymentRepository;
    private final AppointmentRepository appointmentRepository;
    private final CustomerRepository customerRepository;
    private final AppointmentService appointmentService;
    private final NotificationService notificationService;
    private final CurrentUser currentUser;
    private final AppProperties props;
    private final ObjectMapper json;
    private final TransactionTemplate tx;

    public OnlinePaymentService(PayMongoClient payMongo, OnlinePaymentRepository paymentRepository,
                                AppointmentRepository appointmentRepository, CustomerRepository customerRepository,
                                AppointmentService appointmentService, NotificationService notificationService,
                                CurrentUser currentUser, AppProperties props, ObjectMapper json,
                                PlatformTransactionManager transactionManager) {
        this.payMongo = payMongo;
        this.paymentRepository = paymentRepository;
        this.appointmentRepository = appointmentRepository;
        this.customerRepository = customerRepository;
        this.appointmentService = appointmentService;
        this.notificationService = notificationService;
        this.currentUser = currentUser;
        this.props = props;
        this.json = json;
        this.tx = new TransactionTemplate(transactionManager);
    }

    private record Context(Long appointmentId, long amountCentavos, String description) {
    }

    // ------------------------------------------------------------ customer

    public boolean mockMode() {
        return "MOCK".equalsIgnoreCase(props.getPayment().getMode());
    }

    private boolean deskActor() {
        var role = currentUser.get().getRole();
        return role == com.styletrack.entity.enums.Role.SUPER_ADMIN || role == com.styletrack.entity.enums.Role.ADMIN;
    }

    public OnlinePaymentDto.Options options() {
        boolean enabled = mockMode() ? (deskActor() || currentUser.get().getRole() == Role.STYLIST) : payMongo.isConfigured();
        return OnlinePaymentDto.Options.builder().enabled(enabled)
                .methods(enabled ? List.of("QRPH") : List.of()).build();
    }

    /** Starts a GCash or QR Ph payment for one of the signed-in customer's bookings. */
    public OnlinePaymentDto.Started start(Long appointmentId, String rawMethod) {
        if (mockMode() ? !(deskActor() || currentUser.get().getRole() == Role.STYLIST) : !payMongo.isConfigured()) {
            throw new BusinessException("Online payment isn't set up yet. Please pay at the salon.",
                    HttpStatus.SERVICE_UNAVAILABLE);
        }
        String method = normalizeMethod(rawMethod);

        return tx.execute(status -> {
            Appointment a = appointmentRepository.lockForPayment(appointmentId)
                    .orElseThrow(() -> new ResourceNotFoundException("Appointment", appointmentId));
            owned(appointmentId);
            if (paymentRepository.findByAppointmentIdOrderByIdDesc(appointmentId).stream().anyMatch(p -> p.getStatus() == OnlinePaymentStatus.PENDING)) {
                throw new BusinessException("An online payment is already pending. Check its status first.", HttpStatus.CONFLICT);
            }
            if (a.getPaymentStatus() == PaymentStatus.PAID) {
                throw new BusinessException("This booking is already paid", HttpStatus.CONFLICT);
            }
            if (a.getStatus() != AppointmentStatus.ACCEPTED && a.getStatus() != AppointmentStatus.COMPLETED) {
                throw new BusinessException(a.getStatus() == AppointmentStatus.PENDING
                        ? "You can pay once the salon has confirmed your booking."
                        : "This booking can't be paid.");
            }
            long centavos = toCentavos(a.getTotalAmount());
            if (centavos < MIN_CENTAVOS) {
                throw new BusinessException("This booking has nothing to pay online.");
            }
            Context ctx = new Context(a.getId(), centavos,
                    "StyleTrack booking #" + a.getId() + " - " + a.getService().getName());

        PayMongoClient.Started started = mockMode()
                ? new PayMongoClient.Started("mock_" + java.util.UUID.randomUUID(), "pending", null, null, null)
                : payMongo.start(ctx.amountCentavos(), method, ctx.description(),
                    Map.of("appointment_id", String.valueOf(ctx.appointmentId())), returnUrl());

        LocalDateTime expiresAt = LocalDateTime.now().plusSeconds(props.getPaymongo().getQrExpirySeconds());
        OnlinePayment saved = paymentRepository.save(OnlinePayment.builder()
                .appointment(appointmentRepository.getReferenceById(ctx.appointmentId()))
                .paymentIntentId(started.paymentIntentId())
                .method(method)
                .amountCentavos(ctx.amountCentavos())
                .expiresAt(expiresAt)
                .build());

        return OnlinePaymentDto.Started.builder()
                .paymentId(saved.getId())
                .method(method)
                .status(OnlinePaymentStatus.PENDING.name())
                .amount(BigDecimal.valueOf(ctx.amountCentavos(), 2))
                .redirectUrl(started.redirectUrl())
                .qrImage(mockMode() ? mockQr(saved.getPaymentIntentId()) : started.qrImage())
                .testUrl(props.getPaymongo().isLive() ? null : started.testUrl())
                .expiresAt(expiresAt)
                .build();
        });
    }

    /** The latest online payment of one of the customer's bookings; checks with PayMongo while it is pending. */
    public OnlinePaymentDto.Status status(Long appointmentId) {
        OnlinePayment latest = tx.execute(s -> {
            owned(appointmentId);
            return paymentRepository.findFirstByAppointmentIdOrderByIdDesc(appointmentId).orElse(null);
        });
        if (latest == null) {
            return OnlinePaymentDto.Status.builder().status("NONE").build();
        }
        if (latest.getStatus() == OnlinePaymentStatus.PENDING) {
            LocalDateTime checked = latest.getLastCheckedAt();
            if (!latest.getPaymentIntentId().startsWith("mock_") && payMongo.isConfigured()
                    && (checked == null || checked.isBefore(LocalDateTime.now().minus(RECHECK_AFTER)))) {
                settle(latest.getPaymentIntentId());
            }
            latest = paymentRepository.findById(latest.getId()).orElse(latest);
            if (latest.getStatus() == OnlinePaymentStatus.PENDING && latest.getPaymentIntentId().startsWith("mock_") && latest.getExpiresAt() != null
                    && latest.getExpiresAt().isBefore(LocalDateTime.now())) {
                markIfPending(latest.getPaymentIntentId(), OnlinePaymentStatus.EXPIRED, "The payment window ran out");
                latest = paymentRepository.findById(latest.getId()).orElse(latest);
            }
        }
        return OnlinePaymentDto.Status.builder().status(latest.getStatus().name()).method(latest.getMethod())
                .expiresAt(latest.getExpiresAt()).build();
    }

    private String mockQr(String token) {
        try {
            String url = props.getPublicUrl().replaceAll("/+$", "") + "/mock-checkout/" + token;
            var matrix = new com.google.zxing.qrcode.QRCodeWriter().encode(url, com.google.zxing.BarcodeFormat.QR_CODE, 320, 320);
            var bytes = new java.io.ByteArrayOutputStream();
            com.google.zxing.client.j2se.MatrixToImageWriter.writeToStream(matrix, "PNG", bytes);
            return "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(bytes.toByteArray());
        } catch (Exception e) { throw new IllegalStateException("Cannot generate test QR", e); }
    }

    private OnlinePayment mockPayment(String token) {
        if (!mockMode() || !token.matches("mock_[0-9a-f-]{36}")) {
            throw new BusinessException("Test checkout unavailable", HttpStatus.NOT_FOUND);
        }
        return paymentRepository.findByPaymentIntentId(token)
                .orElseThrow(() -> new BusinessException("Test checkout unavailable", HttpStatus.NOT_FOUND));
    }

    public String mockCheckout(String token, boolean confirm) {
        return tx.execute(t -> {
            OnlinePayment known = mockPayment(token);
            Appointment a = appointmentRepository.lockForPayment(known.getAppointment().getId()).orElseThrow();
            OnlinePayment p = paymentRepository.lockByPaymentIntentId(token).orElseThrow();
            if (p.getStatus() == OnlinePaymentStatus.PENDING && !p.getExpiresAt().isAfter(LocalDateTime.now())) {
                p.setStatus(OnlinePaymentStatus.EXPIRED);
            }
            if (confirm && p.getStatus() == OnlinePaymentStatus.PENDING) {
                if (a.getPaymentStatus() == PaymentStatus.PAID ||
                    (a.getStatus() != AppointmentStatus.ACCEPTED && a.getStatus() != AppointmentStatus.COMPLETED) ||
                    toCentavos(a.getTotalAmount()) != p.getAmountCentavos()) {
                    throw new BusinessException("Booking cannot be paid", HttpStatus.CONFLICT);
                }
                appointmentService.markPaid(a.getId(), new AppointmentDto.PaymentRequest("QRPH", token));
                p.setPaidAt(LocalDateTime.now());
                p.setStatus(OnlinePaymentStatus.PAID);
            }
            String action = p.getStatus() == OnlinePaymentStatus.PENDING
                    ? "<form method='post' action='/mock-checkout/" + token + "'><button type='submit'>Confirm test payment</button></form>" : "";            return "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'><title>Test checkout</title></head><body><h1>Jonathan Hair Studio</h1><h2>Test payment only — no real money</h2><p>PHP "
                + BigDecimal.valueOf(p.getAmountCentavos(), 2).toPlainString() + "</p><p>Status: " + p.getStatus().name() + "</p>" + action + "</body></html>";
        });
    }

    // --------------------------------------------------------------- staff

    /** Online payment attempts for the front desk, newest first. Filter by status and/or booking. */
    public List<OnlinePaymentDto.StaffView> listForStaff(OnlinePaymentStatus status, Long appointmentId) {
        return tx.execute(s -> {
            if (!deskActor()) {
                if (currentUser.get().getRole() != Role.STYLIST || appointmentId == null) throw new BusinessException("Appointment required", HttpStatus.FORBIDDEN);
                owned(appointmentId);
            }
            List<OnlinePayment> rows = appointmentId != null
                    ? paymentRepository.findByAppointmentIdOrderByIdDesc(appointmentId)
                    : status != null
                        ? paymentRepository.findTop100ByStatusOrderByIdDesc(status)
                        : paymentRepository.findTop100ByOrderByIdDesc();
            return rows.stream()
                    .filter(p -> status == null || appointmentId == null || p.getStatus() == status)
                    .map(this::toStaffView)
                    .toList();
        });
    }

    public void cancelTestAttempt(Long appointmentId) {
        if (!deskActor() && currentUser.get().getRole() != Role.STYLIST) throw new BusinessException("Only staff can cancel test payments", HttpStatus.FORBIDDEN);
        tx.executeWithoutResult(t -> {
            Appointment a = appointmentRepository.lockForPayment(appointmentId).orElseThrow(() -> new ResourceNotFoundException("Appointment", appointmentId));
            owned(appointmentId);
            if (a.getPaymentStatus() == PaymentStatus.PAID) throw new BusinessException("Already paid", HttpStatus.CONFLICT);
            var pending = paymentRepository.findByAppointmentIdOrderByIdDesc(appointmentId).stream().filter(p -> p.getStatus() == OnlinePaymentStatus.PENDING).toList();
            if (pending.stream().anyMatch(p -> !p.getPaymentIntentId().startsWith("mock_"))) throw new BusinessException("Live QR payment must be resolved by PayMongo", HttpStatus.CONFLICT);
            for (var p : pending) {
                var locked = paymentRepository.lockByPaymentIntentId(p.getPaymentIntentId()).orElseThrow();
                if (locked.getStatus() == OnlinePaymentStatus.PENDING) {
                    locked.setStatus(OnlinePaymentStatus.EXPIRED);
                    locked.setFailureReason("Test checkout cancelled by staff");
                }
            }
        });
    }

    private OnlinePaymentDto.StaffView toStaffView(OnlinePayment p) {
        Appointment a = p.getAppointment();
        OnlinePaymentStatus shown = p.getStatus();
        return OnlinePaymentDto.StaffView.builder()
                .id(p.getId())
                .appointmentId(a.getId())
                .customerName(a.getCustomer().getFullName())
                .serviceName(a.getService().getName())
                .method(p.getMethod())
                .status(shown.name())
                .amount(BigDecimal.valueOf(p.getAmountCentavos(), 2))
                .paymentIntentId(p.getPaymentIntentId())
                .paymongoPaymentId(p.getPaymongoPaymentId())
                .failureReason(p.getFailureReason())
                .expiresAt(p.getExpiresAt())
                .paidAt(p.getPaidAt())
                .createdAt(p.getCreatedAt())
                .build();
    }

    // ------------------------------------------------------------- webhook

    /**
     * Handles a PayMongo webhook that has already passed signature verification. The event only tells us which
     * payment intent to look at: the real state is always fetched from PayMongo.
     */
    public void handleWebhook(String rawBody) {
        JsonNode event;
        try {
            event = json.readTree(rawBody);
        } catch (Exception e) {
            log.warn("PayMongo webhook with unreadable body ignored");
            return;
        }
        JsonNode eventAttributes = event.path("data").path("attributes");
        String type = eventAttributes.path("type").asText("");
        String intentId = eventAttributes.path("data").path("attributes").path("payment_intent_id").asText(null);
        log.info("PayMongo webhook {} (intent {})", type, intentId);
        if (intentId == null || intentId.isBlank()) {
            return; // not about a payment intent (or a shape we don't use); the app's status check covers it
        }
        switch (type) {
            case "payment.paid" -> settle(intentId);
            case "payment.failed" -> {
                String reason = eventAttributes.path("data").path("attributes").path("failed_message").asText("Payment failed");
                markIfPending(intentId, OnlinePaymentStatus.FAILED, reason);
            }
            default -> log.debug("PayMongo webhook {} ignored", type);
        }
    }

    // ---------------------------------------------------------- settlement

    /** Asks PayMongo about the intent and, if it has been paid, marks the booking paid. Safe to call repeatedly. */
    public void settle(String paymentIntentId) {
        if (paymentIntentId.startsWith("mock_")) return;
        OnlinePayment known = paymentRepository.findByPaymentIntentId(paymentIntentId).orElse(null);
        if (known == null) {
            log.warn("PayMongo reported intent {} that we have no record of", paymentIntentId);
            return;
        }
        if (known.getStatus() == OnlinePaymentStatus.PAID || known.getStatus() == OnlinePaymentStatus.NEEDS_REFUND || known.getStatus() == OnlinePaymentStatus.REFUNDED) {
            return;
        }
        tx.executeWithoutResult(s -> paymentRepository.findByPaymentIntentId(paymentIntentId)
                .ifPresent(p -> p.setLastCheckedAt(LocalDateTime.now())));

        PayMongoClient.Intent intent = payMongo.retrieve(paymentIntentId);
        if (!intent.succeeded()) {
            return;
        }

        tx.executeWithoutResult(s -> {
            Long appointmentId = paymentRepository.findByPaymentIntentId(paymentIntentId).orElseThrow().getAppointment().getId();
            Appointment appointment = appointmentRepository.lockForPayment(appointmentId).orElseThrow();
            OnlinePayment p = paymentRepository.lockByPaymentIntentId(paymentIntentId).orElseThrow();
            if (p.getStatus() == OnlinePaymentStatus.PAID || p.getStatus() == OnlinePaymentStatus.NEEDS_REFUND || p.getStatus() == OnlinePaymentStatus.REFUNDED) {
                return;
            }
            if (intent.amountCentavos() != p.getAmountCentavos() || !"PHP".equalsIgnoreCase(intent.currency())) {
                log.error("PayMongo intent {} succeeded with {} {} centavos but we expected {} PHP; NOT marking booking {} paid",
                        paymentIntentId, intent.currency(), intent.amountCentavos(), p.getAmountCentavos(),
                        p.getAppointment().getId());
                p.setStatus(OnlinePaymentStatus.FAILED);
                p.setFailureReason("Amount mismatch - check PayMongo");
                return;
            }
            String reference = intent.paymentId() != null ? intent.paymentId() : paymentIntentId;
            p.setPaymongoPaymentId(intent.paymentId());
            p.setPaidAt(LocalDateTime.now());
            if (appointment.getPaymentStatus() == PaymentStatus.PAID
                    || (appointment.getStatus() != AppointmentStatus.ACCEPTED && appointment.getStatus() != AppointmentStatus.COMPLETED)
                    || toCentavos(appointment.getTotalAmount()) != p.getAmountCentavos()) {
                p.setStatus(OnlinePaymentStatus.PAID);
                p.setFailureReason("Received but not applied to booking; reconcile externally");
                log.warn("PayMongo payment {} arrived for booking {} which is {} / {}: not applied; reconcile externally",
                        reference, appointment.getId(), appointment.getStatus(), appointment.getPaymentStatus());
                return;
            }
            appointmentService.markPaid(appointment.getId(), new AppointmentDto.PaymentRequest(p.getMethod(), reference));
            p.setStatus(OnlinePaymentStatus.PAID);
            notificationService.notifyBooking(appointment, NotificationType.PAYMENT_RECEIVED, "Payment received",
                    "We received your " + ("GCASH".equals(p.getMethod()) ? "GCash" : "QR Ph") + " payment of ₱"
                            + BigDecimal.valueOf(p.getAmountCentavos(), 2).toPlainString() + ". Thank you!");
            notificationService.notifyDesk(appointment, NotificationType.PAYMENT_RECEIVED, "Online payment received",
                    "Paid ₱" + BigDecimal.valueOf(p.getAmountCentavos(), 2).toPlainString()
                            + " by " + ("GCASH".equals(p.getMethod()) ? "GCash" : "QR Ph") + ".");
            log.info("Booking {} paid online via {} ({})", appointment.getId(), p.getMethod(), reference);
        });
    }

    private void markIfPending(String paymentIntentId, OnlinePaymentStatus to, String reason) {
        tx.executeWithoutResult(s -> paymentRepository.lockByPaymentIntentId(paymentIntentId).ifPresent(p -> {
            if (p.getStatus() == OnlinePaymentStatus.PENDING) {
                p.setStatus(to);
                p.setFailureReason(reason == null ? null : reason.length() > 250 ? reason.substring(0, 250) : reason);
            }
        }));
    }

    // -------------------------------------------------------------- helpers

    private String returnUrl() {
        String base = props.getPublicUrl() == null ? "" : props.getPublicUrl().replaceAll("/+$", "");
        return base + "/payment-return";
    }

    static String normalizeMethod(String raw) {
        String key = raw == null ? "" : raw.replaceAll("[^A-Za-z]", "").toUpperCase();
        if (!"QRPH".equals(key)) {
            throw new BusinessException("Online payment method must be QRPH");
        }
        return key;
    }

    static long toCentavos(BigDecimal pesos) {
        if (pesos == null) {
            return 0;
        }
        return pesos.movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValue();
    }

    /** The signed-in customer's own booking; anyone else's looks like it does not exist. */
    private Appointment owned(Long appointmentId) {
        var actor = currentUser.get();
        if (actor.getRole() == com.styletrack.entity.enums.Role.SUPER_ADMIN || actor.getRole() == com.styletrack.entity.enums.Role.ADMIN) {
            return appointmentRepository.findById(appointmentId)
                    .orElseThrow(() -> new ResourceNotFoundException("Appointment", appointmentId));
        }
        if (actor.getRole() == Role.STYLIST) {
            Appointment a = appointmentRepository.findById(appointmentId).orElseThrow(() -> new ResourceNotFoundException("Appointment", appointmentId));
            if (a.getType() != AppointmentType.HOME_SERVICE || a.getStylist().getStylistType() != StylistType.FREELANCE || !a.getStylist().getId().equals(currentUser.requireStylistId())) {
                throw new ResourceNotFoundException("Appointment", appointmentId);
            }
            return a;
        }
        Customer customer = customerRepository.findByUserId(actor.getId())
                .orElseThrow(() -> new BusinessException("No customer profile is linked to this account", HttpStatus.FORBIDDEN));
        Appointment a = appointmentRepository.findById(appointmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Appointment", appointmentId));
        if (!a.getCustomer().getId().equals(customer.getId())) {
            throw new ResourceNotFoundException("Appointment", appointmentId);
        }
        return a;
    }
}
