package com.utangnaloob;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.utangnaloob.entity.NotificationLog;
import com.utangnaloob.entity.User;
import com.utangnaloob.repository.NotificationLogRepository;
import com.utangnaloob.repository.UserRepository;
import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Email over SMTP (how Gmail is used): the app talks to a small fake SMTP server on localhost, so no real
 * email is sent. Checks the login the app uses, the message it sends, and what happens when the server
 * rejects the login or drops the connection.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:smtp;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
        "smtp.host=127.0.0.1",
        "smtp.username=utangnaloob.test@gmail.com",
        // Written with spaces, as Google displays App Passwords; the app must strip them.
        "smtp.password=abcd efgh ijkl mnop",
        "smtp.starttls=false",
        "external.http.connect-timeout-ms=1000",
        "external.http.read-timeout-ms=2000",
        "resend.api.key=", "brevo.api.key=",
        "stripe.secret.key=", "paymongo.secret.key=",
        "twilio.account.sid=", "twilio.auth.token=", "twilio.from.number="
})
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class SmtpEmailTest {

    private static final FakeSmtpServer SMTP = new FakeSmtpServer("utangnaloob.test@gmail.com", "abcdefghijklmnop");

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private NotificationLogRepository notificationLogRepository;

    @DynamicPropertySource
    static void smtpPort(DynamicPropertyRegistry registry) {
        registry.add("smtp.port", SMTP::port);
    }

    @BeforeEach
    void healthyServer() {
        SMTP.mode = "ok";
        SMTP.messages.clear();
    }

    @Test
    @DisplayName("Forgot password emails the reset link over SMTP, logged in with the App Password, and the link works")
    void forgotPasswordSendsResetEmailOverSmtp() throws Exception {
        String email = "applicant@utangnaloob.ph";

        mockMvc.perform(post("/api/auth/forgot-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.resetToken").doesNotExist());

        assertEquals(1, SMTP.messages.size(), "Exactly one email should reach the SMTP server");
        FakeSmtpServer.Received received = SMTP.messages.get(0);
        assertTrue(received.authenticated, "The app must log in before sending");
        assertEquals("<" + email + ">", received.rcptTo);
        assertEquals("<utangnaloob.test@gmail.com>", received.mailFrom);

        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()),
                new ByteArrayInputStream(received.data.getBytes(StandardCharsets.UTF_8)));
        assertTrue(message.getSubject().contains("Reset"));
        assertTrue(message.getFrom()[0].toString().contains("Utang na Loob"));
        String html = findPart(message, "text/html");
        String text = findPart(message, "text/plain");
        assertNotNull(html, "The email must have an HTML part");
        assertNotNull(text, "The email must have a plain-text part");

        Matcher m = Pattern.compile("[?&]token=([A-Za-z0-9_-]+)").matcher(html);
        assertTrue(m.find(), "The email must contain the reset link with its token");

        User user = userRepository.findByEmail(email).orElseThrow();
        assertEquals("SENT", latestResetLog(user).getDispatchStatus());

        mockMvc.perform(post("/api/auth/reset-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "token", m.group(1), "newPassword", "NewPass@123", "confirmPassword", "NewPass@123"))))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("email", email, "password", "NewPass@123"))))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Wrong App Password: a clear 502 message, and the failure is logged as FAILED")
    void wrongAppPasswordIsReported() throws Exception {
        SMTP.mode = "badauth";
        mockMvc.perform(post("/api/auth/forgot-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"borrower@utangnaloob.ph\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value(containsString("couldn't send the reset link")));

        assertTrue(SMTP.messages.isEmpty());
        User user = userRepository.findByEmail("borrower@utangnaloob.ph").orElseThrow();
        NotificationLog log = latestResetLog(user);
        assertEquals("FAILED", log.getDispatchStatus());
        assertTrue(log.getErrorMessage().contains("authentication"), log.getErrorMessage());
    }

    @Test
    @DisplayName("SMTP server drops the connection: the request still answers with a clear 502")
    void droppedConnectionIsReported() throws Exception {
        SMTP.mode = "drop";
        mockMvc.perform(post("/api/auth/forgot-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"delinquent@utangnaloob.ph\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value(containsString("couldn't send the reset link")));
    }

    private NotificationLog latestResetLog(User user) {
        return notificationLogRepository.findByUserIdOrderByCreatedAtDesc(user.getId()).stream()
                .filter(l -> "PASSWORD_RESET".equals(l.getNotificationType())).findFirst().orElseThrow();
    }

    private static String findPart(Part part, String mimeType) throws Exception {
        if (part.isMimeType(mimeType)) {
            return (String) part.getContent();
        }
        if (part.isMimeType("multipart/*")) {
            Multipart multipart = (Multipart) part.getContent();
            for (int i = 0; i < multipart.getCount(); i++) {
                BodyPart child = multipart.getBodyPart(i);
                String found = findPart(child, mimeType);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** Just enough of SMTP (EHLO, AUTH PLAIN, MAIL, RCPT, DATA, QUIT) to receive JavaMail's messages. */
    static final class FakeSmtpServer {
        record Received(boolean authenticated, String mailFrom, String rcptTo, String data) {}

        final List<Received> messages = java.util.Collections.synchronizedList(new ArrayList<>());
        /** "ok", "badauth" (535 on login) or "drop" (closes the connection right after connecting). */
        volatile String mode = "ok";
        private final String expectedAuth;
        private final ServerSocket socket;

        FakeSmtpServer(String username, String password) {
            // AUTH PLAIN carries "authzid NUL username NUL password"; the authzid part is optional.
            this.expectedAuth = username + "\0" + password;
            try {
                socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            Thread acceptor = new Thread(() -> {
                while (!socket.isClosed()) {
                    try {
                        Socket client = socket.accept();
                        Thread handler = new Thread(() -> handle(client), "fake-smtp-client");
                        handler.setDaemon(true);
                        handler.start();
                    } catch (IOException ignored) {
                        return;
                    }
                }
            }, "fake-smtp");
            acceptor.setDaemon(true);
            acceptor.start();
        }

        int port() {
            return socket.getLocalPort();
        }

        private void handle(Socket client) {
            try (client;
                 BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                 OutputStream out = client.getOutputStream()) {
                if ("drop".equals(mode)) {
                    return;
                }
                write(out, "220 fake-smtp ready");
                boolean authenticated = false;
                String mailFrom = null;
                String rcptTo = null;
                String line;
                while ((line = in.readLine()) != null) {
                    String upper = line.toUpperCase();
                    if (upper.startsWith("EHLO") || upper.startsWith("HELO")) {
                        write(out, "250-fake-smtp\r\n250-AUTH PLAIN\r\n250 OK");
                    } else if (upper.startsWith("AUTH PLAIN")) {
                        String credentials = line.length() > "AUTH PLAIN".length() ? line.substring(11).trim() : "";
                        if (credentials.isEmpty()) {
                            write(out, "334 ");
                            credentials = in.readLine().trim();
                        }
                        if (!"badauth".equals(mode) && decodesTo(credentials)) {
                            authenticated = true;
                            write(out, "235 2.7.0 Accepted");
                        } else {
                            write(out, "535 5.7.8 Username and Password not accepted");
                        }
                    } else if (upper.startsWith("MAIL FROM:")) {
                        mailFrom = line.substring(10).trim().split(" ")[0];
                        write(out, "250 OK");
                    } else if (upper.startsWith("RCPT TO:")) {
                        rcptTo = line.substring(8).trim();
                        write(out, "250 OK");
                    } else if (upper.equals("DATA")) {
                        write(out, "354 End data with <CR><LF>.<CR><LF>");
                        StringBuilder data = new StringBuilder();
                        String dataLine;
                        while ((dataLine = in.readLine()) != null && !dataLine.equals(".")) {
                            data.append(dataLine.startsWith("..") ? dataLine.substring(1) : dataLine).append("\r\n");
                        }
                        messages.add(new Received(authenticated, mailFrom, rcptTo, data.toString()));
                        write(out, "250 OK queued");
                    } else if (upper.equals("QUIT")) {
                        write(out, "221 Bye");
                        return;
                    } else {
                        write(out, "250 OK");
                    }
                }
            } catch (IOException ignored) {
                // Client went away.
            }
        }

        private boolean decodesTo(String base64) {
            try {
                String decoded = new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
                return decoded.substring(decoded.indexOf(0) + 1).equals(expectedAuth);
            } catch (IllegalArgumentException e) {
                return false;
            }
        }

        private static void write(OutputStream out, String reply) throws IOException {
            out.write((reply + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }
}
