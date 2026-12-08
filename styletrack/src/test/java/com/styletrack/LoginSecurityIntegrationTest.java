package com.styletrack;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.styletrack.entity.ActivityLog;
import com.styletrack.repository.ActivityLogRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:login_security;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "styletrack.otp.enabled=true",
        "styletrack.otp.resend-cooldown-seconds=0",
        "styletrack.mail.host=smtp.test",
        "styletrack.seed.admin-email=owner@example.com"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LoginSecurityIntegrationTest {

    private static final String OWNER_PASSWORD = "ChangeMe123!";
    private static final String STAFF_PASSWORD = "Password123";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private ActivityLogRepository activityLogRepository;
    @Autowired
    private JdbcTemplate jdbc;
    @MockBean
    private JavaMailSender mailSender;

    @Test
    void backOfficeLoginNeedsTheEmailedCode() throws Exception {
        JsonNode challenge = read(login("admin", OWNER_PASSWORD).andExpect(status().isOk())
                .andExpect(jsonPath("$.otpRequired").value(true))
                .andExpect(jsonPath("$.otpSentTo").value("o***@example.com"))
                .andExpect(jsonPath("$.token").doesNotExist()));
        String code = lastCode();

        verifyOtp(challenge.get("challengeId").asText(), wrong(code)).andExpect(status().isUnauthorized());
        verifyOtp(challenge.get("challengeId").asText(), code).andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andExpect(jsonPath("$.user.role").value("SUPER_ADMIN"));

        // single use
        verifyOtp(challenge.get("challengeId").asText(), code).andExpect(status().isUnauthorized());
    }

    @Test
    void aCodeDiesAfterThreeWrongGuessesAndResendReplacesIt() throws Exception {
        String owner = ownerToken();
        createStaff(owner, "guesser");

        String challengeId = read(login("guesser", STAFF_PASSWORD)).get("challengeId").asText();
        String first = lastCode();
        post("/api/auth/login/resend-otp", Map.of("challengeId", challengeId)).andExpect(status().isOk());
        String second = lastCode();
        if (!first.equals(second)) {
            verifyOtp(challengeId, first).andExpect(status().isUnauthorized());
        }

        String next = read(login("guesser", STAFF_PASSWORD)).get("challengeId").asText();
        String code = lastCode();
        for (int i = 0; i < 3; i++) {
            verifyOtp(next, wrong(code)).andExpect(status().isUnauthorized());
        }
        verifyOtp(next, code).andExpect(status().isUnauthorized());
    }

    @Test
    void threeWrongPasswordsLockStaffButNotTheOwner() throws Exception {
        String owner = ownerToken();
        long userId = createStaff(owner, "locked1");

        login("locked1", "wrong-password").andExpect(status().isUnauthorized());
        login("locked1", "wrong-password").andExpect(status().isUnauthorized());
        login("locked1", "wrong-password").andExpect(status().isLocked());
        // even the right password is refused while locked, and no code goes out
        login("locked1", STAFF_PASSWORD).andExpect(status().isLocked());

        // the attempts and the audit trail survive the refused logins
        assertThat(activityLogRepository.findAll()).extracting(ActivityLog::getAction)
                .contains(ActivityLog.Action.LOGIN_FAILED, ActivityLog.Action.ACCOUNT_LOCKED);

        mvc.perform(put("/api/users/" + userId + "/unlock").header("Authorization", "Bearer " + owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.locked").value(false));
        login("locked1", STAFF_PASSWORD).andExpect(status().isOk())
                .andExpect(jsonPath("$.otpRequired").value(true));

        // an expired lock also lets them back in, with a clean count
        jdbc.update("update users set locked_until = now() - interval '1' minute, failed_login_attempts = 3"
                + " where id = ?", userId);
        login("locked1", "wrong-password").andExpect(status().isUnauthorized());
        login("locked1", STAFF_PASSWORD).andExpect(status().isOk());

        for (int i = 0; i < 6; i++) {
            login("admin", "wrong-password").andExpect(status().isUnauthorized());
        }
        login("admin", OWNER_PASSWORD).andExpect(status().isOk());
    }

    @Test
    void aStylistIsLockedToo() throws Exception {
        String owner = ownerToken();
        send(owner, "/api/stylists", Map.of("fullName", "Rae Lim", "email", "rae@example.com",
                "username", "rae", "password", STAFF_PASSWORD)).andExpect(status().isCreated());
        login("rae", "wrong-password");
        login("rae", "wrong-password");
        login("rae", "wrong-password").andExpect(status().isLocked());
    }

    @Test
    void customersSkipTheCodeAndNeverLock() throws Exception {
        post("/api/auth/register", Map.of("fullName", "Lea Ramos", "phone", "09175550100", "password", STAFF_PASSWORD))
                .andExpect(status().isCreated());
        for (int i = 0; i < 4; i++) {
            login("09175550100", "wrong-password").andExpect(status().isUnauthorized());
        }
        login("09175550100", STAFF_PASSWORD).andExpect(status().isOk())
                .andExpect(jsonPath("$.otpRequired").value(false))
                .andExpect(jsonPath("$.token").isNotEmpty());
    }

    @Test
    void staffAccountsMustHaveAnEmail() throws Exception {
        String owner = ownerToken();
        send(owner, "/api/users", Map.of("username", "noemail", "password", STAFF_PASSWORD,
                "fullName", "No Email", "role", "ADMIN")).andExpect(status().isBadRequest());
        send(owner, "/api/stylists", Map.of("fullName", "No Email", "username", "noemail2",
                "password", STAFF_PASSWORD)).andExpect(status().isBadRequest());

        // an older account without one is refused rather than let in on the password alone
        createStaff(owner, "legacy");
        jdbc.update("update users set email = null where username = 'legacy'");
        login("legacy", STAFF_PASSWORD).andExpect(status().isForbidden());
    }

    private String ownerToken() throws Exception {
        String challengeId = read(login("admin", OWNER_PASSWORD)).get("challengeId").asText();
        return read(verifyOtp(challengeId, lastCode())).get("token").asText();
    }

    private long createStaff(String owner, String username) throws Exception {
        return read(send(owner, "/api/users", Map.of("username", username, "password", STAFF_PASSWORD,
                "fullName", "Front Desk", "email", username + "@example.com", "role", "ADMIN"))
                .andExpect(status().isCreated())).get("id").asLong();
    }

    private ResultActions login(String username, String password) throws Exception {
        return post("/api/auth/login", Map.of("username", username, "password", password));
    }

    private ResultActions verifyOtp(String challengeId, String code) throws Exception {
        return post("/api/auth/login/verify-otp", Map.of("challengeId", challengeId, "code", code));
    }

    private ResultActions post(String path, Map<String, ?> body) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private ResultActions send(String token, String path, Map<String, ?> body) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private JsonNode read(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private String lastCode() {
        ArgumentCaptor<SimpleMailMessage> mail = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender, atLeastOnce()).send(mail.capture());
        Matcher matcher = Pattern.compile("\\b\\d{6}\\b").matcher(mail.getValue().getText());
        assertThat(matcher.find()).isTrue();
        return matcher.group();
    }

    private static String wrong(String code) {
        return code.equals("000000") ? "000001" : "000000";
    }
}
