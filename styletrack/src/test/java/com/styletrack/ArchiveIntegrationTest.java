package com.styletrack;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.styletrack.entity.Appointment;
import com.styletrack.entity.Customer;
import com.styletrack.entity.ServiceItem;
import com.styletrack.entity.Stylist;
import com.styletrack.entity.enums.AppointmentStatus;
import com.styletrack.entity.enums.AppointmentType;
import com.styletrack.entity.enums.PaymentStatus;
import com.styletrack.repository.AppointmentRepository;
import com.styletrack.repository.CustomerRepository;
import com.styletrack.repository.ServiceItemRepository;
import com.styletrack.repository.StylistRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:archive;MODE=PostgreSQL;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ArchiveIntegrationTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CustomerRepository customerRepository;
    @Autowired
    private StylistRepository stylistRepository;
    @Autowired
    private ServiceItemRepository serviceRepository;
    @Autowired
    private AppointmentRepository appointmentRepository;

    @Test
    void deletingACustomerArchivesThemAndLeavesABacktrack() throws Exception {
        String admin = adminToken();
        String reg = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fullName", "Lea Ramos", "phone", "09175550111",
                                "password", "Password123"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String customerToken = json.readTree(reg).get("token").asText();
        long id = customerRepository.findAll().stream().filter(c -> c.getPhone().equals("09175550111"))
                .findFirst().orElseThrow().getId();

        mvc.perform(delete("/api/customers/" + id).param("reason", "Asked to be removed")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/customers?q=09175550111").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(get("/api/customers/archived?q=09175550111").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].archivedAt").isNotEmpty());
        // still in the database, and their app login stopped working
        mvc.perform(get("/api/customers/" + id).header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));
        mvc.perform(get("/api/me").header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isUnauthorized());

        mvc.perform(put("/api/customers/" + id + "/reactivate").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.archivedAt").doesNotExist());
        mvc.perform(get("/api/me").header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk());

        // both steps are in the backtrack, newest first, and survive the restore
        mvc.perform(get("/api/customers/archive-records?customerId=" + id).header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].action").value("RESTORED"))
                .andExpect(jsonPath("$.content[1].action").value("ARCHIVED"))
                .andExpect(jsonPath("$.content[1].reason").value("Asked to be removed"))
                .andExpect(jsonPath("$.content[1].performedByName").value("Owner"))
                .andExpect(jsonPath("$.content[1].customerName").value("Lea Ramos"));
        mvc.perform(get("/api/log-reports?action=CUSTOMER_ARCHIVED").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    void recordsPastOneYearMoveToTheBacklogWithoutLeavingReports() throws Exception {
        String admin = adminToken();
        Customer customer = customerRepository.save(Customer.builder().fullName("Old Client").phone("09170000001").build());
        Stylist stylist = stylistRepository.save(Stylist.builder().fullName("Old Stylist").build());
        ServiceItem service = serviceRepository.save(ServiceItem.builder().name("Cut").category("Hair")
                .price(new BigDecimal("500")).durationMinutes(30).build());

        LocalDateTime old = LocalDateTime.now().minusMonths(13).toLocalDate().atTime(9, 0); // the bookings share a day
        Appointment paid = booking(customer, stylist, service, old, AppointmentStatus.COMPLETED, PaymentStatus.PAID);
        Appointment owed = booking(customer, stylist, service, old.plusHours(1), AppointmentStatus.COMPLETED,
                PaymentStatus.UNPAID);
        Appointment open = booking(customer, stylist, service, old.plusHours(2), AppointmentStatus.ACCEPTED,
                PaymentStatus.UNPAID);
        Appointment recent = booking(customer, stylist, service, LocalDateTime.now().minusMonths(2),
                AppointmentStatus.COMPLETED, PaymentStatus.PAID);

        long formerStaff = id(mvc.perform(post("/api/users").header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of(
                        "username", "former", "password", "Password123", "fullName", "Former Staff",
                        "email", "former@example.com", "role", "ADMIN"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        jdbc.update("update users set active = false, updated_at = ? where id = ?", old, formerStaff);
        long stillHere = id(mvc.perform(post("/api/users").header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of(
                        "username", "current", "password", "Password123", "fullName", "Current Staff",
                        "email", "current@example.com", "role", "ADMIN"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        jdbc.update("update users set updated_at = ? where id = ?", old, stillHere);
        // the owner account is old too, but must never go
        jdbc.update("update users set updated_at = ? where username = 'admin'", old);
        jdbc.update("update stylists set active = false, updated_at = ? where id = ?", old, stylist.getId());
        jdbc.update("update activity_logs set created_at = ?", old);

        mvc.perform(post("/api/archive/run").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sales").value(1))
                .andExpect(jsonPath("$.staff").value(1))
                .andExpect(jsonPath("$.stylists").value(1));

        // running again finds nothing new
        mvc.perform(post("/api/archive/run").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sales").value(0)).andExpect(jsonPath("$.staff").value(0));

        // the paid sale left the live list; money owed, open and recent bookings did not
        mvc.perform(get("/api/appointments?customerId=" + customer.getId()).header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(3));
        mvc.perform(get("/api/archive/sales").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(paid.getId()));
        mvc.perform(get("/api/appointments/" + paid.getId()).header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.archivedAt").isNotEmpty());
        mvc.perform(get("/api/customers/" + customer.getId() + "/history").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(4));

        // last year's sales report is still right
        String day = old.toLocalDate().toString();
        mvc.perform(get("/api/reports/summary?from=" + day + "&to=" + day).header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.revenue").value(1000));

        mvc.perform(get("/api/archive/staff").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].username").value("former"));
        mvc.perform(get("/api/users").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.username == 'former')]").isEmpty())
                .andExpect(jsonPath("$[?(@.username == 'current')]").isNotEmpty())
                .andExpect(jsonPath("$[?(@.username == 'admin')]").isNotEmpty());
        mvc.perform(get("/api/archive/stylists").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].fullName").value("Old Stylist"));
        mvc.perform(get("/api/stylists").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.fullName == 'Old Stylist')]").isEmpty());

        // old activity logs moved too; the archive run itself is logged in the live trail
        mvc.perform(get("/api/log-reports?action=LOGIN_SUCCESS").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(get("/api/log-reports?action=DATA_ARCHIVED").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(get("/api/archive/activity-logs").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content").isNotEmpty());

        // bringing someone back takes them out of the backlog
        mvc.perform(put("/api/users/" + formerStaff).header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of(
                                "fullName", "Former Staff", "email", "former@example.com",
                                "role", "ADMIN", "active", true))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.archivedAt").doesNotExist());

        // the backlog belongs to the owner
        String staffToken = login("current", "Password123");
        mvc.perform(get("/api/archive/summary").header("Authorization", "Bearer " + staffToken))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/archive/summary").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.retentionMonths").value(12));
    }

    private Appointment booking(Customer customer, Stylist stylist, ServiceItem service, LocalDateTime start,
                                AppointmentStatus status, PaymentStatus payment) {
        return appointmentRepository.save(Appointment.builder().customer(customer).stylist(stylist).service(service)
                .startTime(start).endTime(start.plusMinutes(30)).type(AppointmentType.SALON).status(status)
                .paymentStatus(payment).totalAmount(new BigDecimal("500")).build());
    }

    private String adminToken() throws Exception {
        return login("admin", "ChangeMe123!");
    }

    private String login(String username, String password) throws Exception {
        String response = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("token").asText();
    }

    private long id(String response) throws Exception {
        JsonNode node = json.readTree(response);
        return node.get("id").asLong();
    }
}
