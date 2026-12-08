package com.styletrack;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:notifications;MODE=PostgreSQL;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class NotificationIntegrationTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;

    @Test
    void theBellFollowsTheRole() throws Exception {
        String owner = login("admin", "ChangeMe123!");
        id(send(post("/api/users"), owner, Map.of("username", "desk", "password", "Password123",
                "fullName", "Front Desk", "email", "desk@example.com", "role", "ADMIN"))
                .andExpect(status().isCreated()));
        String desk = login("desk", "Password123");

        long serviceId = id(send(post("/api/services"), owner, Map.of(
                "name", "Haircut", "price", 500, "durationMinutes", 60, "homeServiceAvailable", false)));
        long anna = stylist(owner, "Anna Reyes", "anna");
        long marco = stylist(owner, "Marco Santos", "marco");
        String annaToken = login("anna", "Stylist@123");
        String marcoToken = login("marco", "Stylist@123");

        String reg = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fullName", "Lea Ramos", "phone", "09175550222",
                                "password", "Password123"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String customer = json.readTree(reg).get("token").asText();

        // a customer picks Anna: the desk and Anna hear about it, Marco does not
        LocalDate day = LocalDate.now().plusDays(3);
        long booking = id(send(post("/api/me/appointments"), customer, Map.of("stylistId", anna,
                "serviceId", serviceId, "type", "SALON", "startTime", day + "T10:00:00"))
                .andExpect(status().isCreated()));

        unread(owner, 1);
        unread(desk, 1);
        unread(annaToken, 1);
        unread(marcoToken, 0);
        mvc.perform(get("/api/notifications").header("Authorization", "Bearer " + annaToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].title").value("A customer booked you"))
                .andExpect(jsonPath("$.content[0].appointmentId").value(booking))
                .andExpect(jsonPath("$.content[0].message").value(org.hamcrest.Matchers.startsWith("Lea Ramos: Haircut")));
        mvc.perform(get("/api/notifications").header("Authorization", "Bearer " + desk))
                .andExpect(jsonPath("$.content[0].title").value("New booking request"));

        // moved to Marco by the customer: both stylists and the desk are told
        send(put("/api/me/appointments/" + booking + "/reschedule"), customer, Map.of(
                "startTime", day + "T11:00:00", "stylistId", marco)).andExpect(status().isOk());
        unread(desk, 2);
        unread(annaToken, 2);
        unread(marcoToken, 1);

        // one person reading does not clear it for anyone else, and nobody can touch another's notification
        String deskList = mvc.perform(get("/api/notifications").header("Authorization", "Bearer " + desk))
                .andReturn().getResponse().getContentAsString();
        long deskItem = json.readTree(deskList).get("content").get(0).get("id").asLong();
        mvc.perform(put("/api/notifications/" + deskItem + "/seen").header("Authorization", "Bearer " + marcoToken))
                .andExpect(status().isNotFound());
        mvc.perform(put("/api/notifications/" + deskItem + "/seen").header("Authorization", "Bearer " + desk))
                .andExpect(status().isNoContent());
        unread(desk, 1);
        unread(owner, 2);
        mvc.perform(put("/api/notifications/seen-all").header("Authorization", "Bearer " + owner))
                .andExpect(status().isNoContent());
        unread(owner, 0);
        unread(desk, 1);

        // a customer cancelling reaches the desk and the current stylist only
        mvc.perform(put("/api/me/appointments/" + booking + "/cancel").header("Authorization", "Bearer " + customer))
                .andExpect(status().isOk());
        unread(owner, 1);
        unread(marcoToken, 2);
        unread(annaToken, 2);

        // a booking made at the desk only goes to the stylist it is for
        long walkIn = id(send(post("/api/customers"), desk, Map.of("fullName", "Walk In", "phone", "09170000099")));
        send(post("/api/appointments"), desk, Map.of("customerId", walkIn, "stylistId", anna,
                "serviceId", serviceId, "type", "SALON", "startTime", day + "T14:00:00"))
                .andExpect(status().isCreated());
        unread(annaToken, 3);
        unread(owner, 1);
        mvc.perform(get("/api/notifications").header("Authorization", "Bearer " + annaToken))
                .andExpect(jsonPath("$.content[0].title").value("New booking assigned to you"));

        // the customer keeps their own feed, and has no way into the staff bell
        mvc.perform(get("/api/notifications").header("Authorization", "Bearer " + customer))
                .andExpect(status().isForbidden());
    }

    private long stylist(String owner, String name, String username) throws Exception {
        long id = id(send(post("/api/stylists"), owner, Map.of("fullName", name,
                "email", username + "@example.com", "username", username, "password", "Stylist@123")));
        for (DayOfWeek day : DayOfWeek.values()) {
            send(post("/api/stylists/" + id + "/schedules"), owner, Map.of("dayOfWeek", day.name(),
                    "startTime", "09:00", "endTime", "18:00", "homeServiceAvailable", false))
                    .andExpect(status().isCreated());
        }
        return id;
    }

    private void unread(String token, int count) throws Exception {
        mvc.perform(get("/api/notifications/unread-count").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.unread").value(count));
    }

    private String login(String username, String password) throws Exception {
        String response = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("token").asText();
    }

    private ResultActions send(MockHttpServletRequestBuilder builder, String token, Object body) throws Exception {
        return mvc.perform(builder.header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private long id(ResultActions result) throws Exception {
        JsonNode node = json.readTree(result.andReturn().getResponse().getContentAsString());
        return node.get("id").asLong();
    }
}
