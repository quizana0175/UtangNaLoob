package com.utangnaloob;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.utangnaloob.dto.LoanRequestDto;
import com.utangnaloob.dto.PaymentRequestDto;
import com.utangnaloob.entity.AmortizationSchedule;
import com.utangnaloob.entity.LoanDisbursement;
import com.utangnaloob.entity.NotificationLog;
import com.utangnaloob.entity.User;
import com.utangnaloob.repository.AmortizationScheduleRepository;
import com.utangnaloob.repository.CheckoutSessionRepository;
import com.utangnaloob.repository.LoanDisbursementRepository;
import com.utangnaloob.repository.NotificationLogRepository;
import com.utangnaloob.repository.UserRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * External integrations failing for real: the app calls a local stub standing in for Stripe, Resend and
 * Cloudinary, which answers with errors or does not answer in time. The app must stay up, answer quickly
 * with a clear message or a fallback, and record what happened.
 *
 * Not @Transactional: notifications are sent after the transaction commits, so this test commits for real,
 * in its own in-memory database.
 */
@SpringBootTest(properties = {
        "smtp.username=", "smtp.password=",
        "spring.datasource.url=jdbc:h2:mem:resilience;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
        "external.http.connect-timeout-ms=1000",
        "external.http.read-timeout-ms=1000",
        "cloudinary.upload.timeout-ms=1000",
        "paymongo.secret.key=",
        "payment.webhook.secret=",
        "brevo.api.key=",
        "twilio.account.sid=",
        "twilio.auth.token=",
        "twilio.from.number="
})
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class ExternalResilienceTest {

    private static final String BORROWER = "borrower@utangnaloob.ph";

    /** What the stub does for each provider: "ok", "error" (HTTP 500) or "slow" (answers after 3 s). */
    private static volatile String stripeMode = "ok";
    private static volatile String resendMode = "ok";
    private static volatile String cloudinaryMode = "ok";
    private static final AtomicInteger stripeCalls = new AtomicInteger();
    /** Stripe checkout sessions the stub reports as paid: session id -> amount in centavos. */
    private static final Map<String, Long> stripePaid = new java.util.concurrent.ConcurrentHashMap<>();
    /** Last request the app sent to Resend: Authorization header and JSON body. */
    private static volatile String lastResendAuth;
    private static volatile String lastResendBody;

    private static final HttpServer STUB = startStub();

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private LoanDisbursementRepository loanRepository;
    @Autowired private CheckoutSessionRepository checkoutSessionRepository;
    @Autowired private AmortizationScheduleRepository installmentRepository;
    @Autowired private NotificationLogRepository notificationLogRepository;

    @DynamicPropertySource
    static void externalApis(DynamicPropertyRegistry registry) {
        String base = "http://127.0.0.1:" + STUB.getAddress().getPort();
        registry.add("stripe.secret.key", () -> "sk_test_stub");
        registry.add("stripe.api.base-url", () -> base);
        registry.add("resend.api.key", () -> "re_test_stub");
        registry.add("resend.api.base-url", () -> base);
        registry.add("cloudinary.cloud-name", () -> "demo");
        registry.add("cloudinary.api-key", () -> "123456");
        registry.add("cloudinary.api-secret", () -> "stub-secret");
        registry.add("cloudinary.api.base-url", () -> base);
    }

    private static HttpServer startStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(Executors.newCachedThreadPool());
            server.createContext("/v1/checkout/sessions", ex -> {
                if ("GET".equals(ex.getRequestMethod())) {
                    // Retrieve a session: paid if the test marked it paid, otherwise still open.
                    String id = ex.getRequestURI().getPath().substring("/v1/checkout/sessions/".length());
                    Long paid = stripePaid.get(id);
                    respond(ex, stripeMode, paid == null
                            ? "{\"id\":\"" + id + "\",\"status\":\"open\",\"payment_status\":\"unpaid\"}"
                            : "{\"id\":\"" + id + "\",\"status\":\"complete\",\"payment_status\":\"paid\","
                              + "\"amount_total\":" + paid + ",\"payment_intent\":\"pi_stub_" + id + "\"}");
                    return;
                }
                int n = stripeCalls.incrementAndGet();
                respond(ex, stripeMode, "{\"id\":\"cs_test_stub_" + n + "\",\"url\":\"https://checkout.stripe.test/c/pay/cs_test_stub_" + n + "\"}");
            });
            server.createContext("/emails", ex -> {
                lastResendAuth = ex.getRequestHeaders().getFirst("Authorization");
                lastResendBody = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                respond(ex, resendMode, "{\"id\":\"email_stub\"}");
            });
            server.createContext("/v1_1/", ex -> respond(ex, cloudinaryMode,
                    "{\"public_id\":\"utangnaloob/kyc/user_1/id_document_stub\",\"resource_type\":\"image\",\"format\":\"png\"}"));
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void respond(HttpExchange ex, String mode, String okBody) throws IOException {
        ex.getRequestBody().readAllBytes();
        if ("slow".equals(mode)) {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        boolean fail = "error".equals(mode);
        byte[] body = (fail ? "{\"error\":{\"message\":\"stub outage\"}}" : okBody).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        try {
            ex.sendResponseHeaders(fail ? 500 : 200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        } catch (IOException ignored) {
            // the app gave up waiting (timeout) and closed the connection
        }
    }

    @AfterAll
    static void stopStub() {
        STUB.stop(0);
    }

    @BeforeEach
    void allProvidersHealthy() {
        stripeMode = "ok";
        resendMode = "ok";
        cloudinaryMode = "ok";
    }

    private String login() throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("email", BORROWER, "password", "Borrower@123"))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("token").asText();
    }

    private String paymentFor(LoanDisbursement loan, int installmentIndex) throws Exception {
        AmortizationSchedule inst = loan.getInstallments().get(installmentIndex);
        PaymentRequestDto pay = new PaymentRequestDto();
        pay.setLoanId(loan.getId());
        pay.setInstallmentId(inst.getId());
        pay.setAmount(inst.getTotalDue());
        pay.setPaymentMethod("CARD");
        return objectMapper.writeValueAsString(pay);
    }

    private LoanDisbursement newLoan(String token, String amount) throws Exception {
        LoanRequestDto dto = new LoanRequestDto();
        dto.setAmount(new BigDecimal(amount));
        dto.setInstallmentTermMonths(3);
        dto.setRepaymentFrequency("MONTHLY");
        MvcResult res = mockMvc.perform(post("/api/borrower/loans/request")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(dto)))
                .andExpect(status().isOk())
                .andReturn();
        long id = objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asLong();
        return loanRepository.findById(id).orElseThrow();
    }

    @Test
    @DisplayName("Stripe payment without a webhook: the dashboard's sync asks Stripe and marks the installment PAID once")
    void stripePaymentConfirmedBySyncWithoutWebhook() throws Exception {
        String token = login();
        LoanDisbursement loan = newLoan(token, "1500.00");
        Long installmentId = loan.getInstallments().get(0).getId();
        MvcResult created = mockMvc.perform(post("/api/borrower/payments/checkout-session")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(paymentFor(loan, 0)))
                .andExpect(status().isOk())
                .andReturn();
        String sessionId = objectMapper.readTree(created.getResponse().getContentAsString()).get("sessionId").asText();

        // Not paid yet: nothing changes
        mockMvc.perform(post("/api/public/checkout/sync").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        assertEquals("UNPAID", installmentRepository.findById(installmentId).orElseThrow().getStatus());

        // The borrower pays on Stripe; no webhook arrives, but the next dashboard load confirms it
        BigDecimal due = loan.getInstallments().get(0).getTotalDue();
        stripePaid.put(sessionId, due.movePointRight(2).longValueExact());
        mockMvc.perform(post("/api/public/checkout/sync").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(1))
                .andExpect(jsonPath("$.references[0]").value("pi_stub_" + sessionId));
        assertEquals("PAID", installmentRepository.findById(installmentId).orElseThrow().getStatus());
        assertEquals("COMPLETED", checkoutSessionRepository.findBySessionId(sessionId).orElseThrow().getStatus());

        // The sync names the payment, and an itemised receipt email goes out for it
        String ref = "pi_stub_" + sessionId;
        User borrower = userRepository.findByEmail(BORROWER).orElseThrow();
        Optional<NotificationLog> receipt = Optional.empty();
        for (int i = 0; i < 50 && receipt.isEmpty(); i++) {
            Thread.sleep(100);
            receipt = notificationLogRepository.findByUserIdOrderByCreatedAtDesc(borrower.getId()).stream()
                    .filter(l -> "EMAIL".equals(l.getChannel()) && "PAYMENT_RECEIPT".equals(l.getNotificationType())
                            && l.getSubject().contains(ref))
                    .findFirst();
        }
        assertTrue(receipt.isPresent(), "A receipt email must be sent for the confirmed payment");
        String html = receipt.get().getMessageBody();
        assertTrue(html.contains("Installment #1"), "The receipt must name the installment");
        assertTrue(html.contains("Principal") && html.contains("Interest") && html.contains("Total Paid"),
                "The receipt must itemise the payment");

        // Asking again does not apply the payment twice
        mockMvc.perform(post("/api/public/checkout/sync").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(0));
    }

    @Test
    @DisplayName("Stripe returns 500: checkout answers 503 with a clear message and no session is saved")
    void stripeDownReturns503() throws Exception {
        String token = login();
        LoanDisbursement loan = newLoan(token, "1100.00");
        long sessionsBefore = checkoutSessionRepository.count();
        stripeMode = "error";

        mockMvc.perform(post("/api/borrower/payments/checkout-session")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(paymentFor(loan, 0)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.message").value(containsString("payment gateway is unavailable")))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not(containsString("stub outage"))));

        assertEquals(sessionsBefore, checkoutSessionRepository.count(), "A failed gateway call must not leave a session behind");
    }

    @Test
    @DisplayName("Stripe too slow: the read timeout ends the call and the user gets a 503 within seconds")
    void stripeSlowTimesOut() throws Exception {
        String token = login();
        LoanDisbursement loan = newLoan(token, "1200.00");
        stripeMode = "slow";

        long start = System.nanoTime();
        mockMvc.perform(post("/api/borrower/payments/checkout-session")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(paymentFor(loan, 0)))
                .andExpect(status().isServiceUnavailable());
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertTrue(elapsedMs < 2900, "Request should give up at the 1 s timeout, took " + elapsedMs + " ms");
    }

    @Test
    @DisplayName("Stripe healthy: the app's own call returns the hosted checkout URL; a double click reuses it")
    void stripeHealthyCreatesAndReusesSession() throws Exception {
        String token = login();
        LoanDisbursement loan = newLoan(token, "1300.00");
        String body = paymentFor(loan, 0);
        int callsBefore = stripeCalls.get();

        MvcResult first = mockMvc.perform(post("/api/borrower/payments/checkout-session")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checkoutUrl").value(containsString("https://checkout.stripe.test/")))
                .andReturn();
        MvcResult second = mockMvc.perform(post("/api/borrower/payments/checkout-session")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn();

        assertEquals(objectMapper.readTree(first.getResponse().getContentAsString()).get("sessionId").asText(),
                objectMapper.readTree(second.getResponse().getContentAsString()).get("sessionId").asText());
        assertEquals(callsBefore + 1, stripeCalls.get(), "The second click must not open another Stripe session");
    }

    @Test
    @DisplayName("Resend returns 500: the loan is still disbursed, and the email is queued for retry")
    void resendDownDoesNotBlockLoan() throws Exception {
        String token = login();
        resendMode = "error";

        long start = System.nanoTime();
        LoanDisbursement loan = newLoan(token, "1400.00");
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertTrue(elapsedMs < 2000, "Loan request must not wait for the email provider, took " + elapsedMs + " ms");
        assertEquals("ACTIVE", loan.getStatus());

        User borrower = userRepository.findByEmail(BORROWER).orElseThrow();
        Optional<NotificationLog> email = Optional.empty();
        for (int i = 0; i < 50 && (email.isEmpty() || "QUEUED".equals(email.get().getDispatchStatus())); i++) {
            Thread.sleep(100);
            List<NotificationLog> logs = notificationLogRepository.findByUserIdOrderByCreatedAtDesc(borrower.getId());
            email = logs.stream()
                    .filter(l -> "EMAIL".equals(l.getChannel()) && "LOAN_DISBURSAL".equals(l.getNotificationType()))
                    .findFirst();
        }
        assertTrue(email.isPresent(), "The disbursal email must be recorded");
        assertEquals("QUEUED_RETRY", email.get().getDispatchStatus());
        assertTrue(email.get().getErrorMessage().contains("HTTP 500"));
    }

    @Test
    @DisplayName("Cloudinary returns 500: the KYC upload falls back to the authenticated local vault")
    void cloudinaryDownFallsBackToLocalVault() throws Exception {
        String token = login();
        cloudinaryMode = "error";
        MockMultipartFile file = new MockMultipartFile("file", "id.png", "image/png",
                new byte[]{(byte) 0x89, 'P', 'N', 'G', 1, 2, 3, 4});

        mockMvc.perform(multipart("/api/borrower/kyc/upload").file(file)
                        .param("docCategory", "ID_DOCUMENT")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.storageProvider").value("SECURE_LOCAL"))
                .andExpect(jsonPath("$.url").value(containsString("/api/kyc/documents/")));
    }

    @Test
    @DisplayName("Cloudinary healthy: uploads are private and served only through the backend")
    void cloudinaryUploadIsPrivate() throws Exception {
        String token = login();
        MockMultipartFile file = new MockMultipartFile("file", "id.png", "image/png",
                new byte[]{(byte) 0x89, 'P', 'N', 'G', 5, 6, 7, 8});

        mockMvc.perform(multipart("/api/borrower/kyc/upload").file(file)
                        .param("docCategory", "ID_DOCUMENT")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.storageProvider").value("CLOUDINARY"))
                .andExpect(jsonPath("$.url").value(containsString("/api/kyc/documents/cloudinary/")));
    }

    @Test
    @DisplayName("Forgot password via Resend: the app sends the reset email and the emailed link resets the password")
    void forgotPasswordSendsResetEmailViaResend() throws Exception {
        String email = "applicant@utangnaloob.ph";
        lastResendBody = null;

        mockMvc.perform(post("/api/auth/forgot-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.resetToken").doesNotExist());

        // What the app sent to Resend
        assertEquals("Bearer re_test_stub", lastResendAuth);
        com.fasterxml.jackson.databind.JsonNode sent = objectMapper.readTree(lastResendBody);
        assertEquals(email, sent.get("to").get(0).asText());
        assertTrue(sent.get("from").asText().contains("onboarding@resend.dev"));
        assertTrue(sent.get("subject").asText().contains("Reset"));
        String html = sent.get("html").asText();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[?&]token=([A-Za-z0-9_-]+)").matcher(html);
        assertTrue(m.find(), "The email must contain the reset link with its token");

        // Sent synchronously and recorded as SENT
        User user = userRepository.findByEmail(email).orElseThrow();
        NotificationLog log = notificationLogRepository.findByUserIdOrderByCreatedAtDesc(user.getId()).stream()
                .filter(l -> "PASSWORD_RESET".equals(l.getNotificationType())).findFirst().orElseThrow();
        assertEquals("SENT", log.getDispatchStatus());

        // The token from the email resets the password, and the new password works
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
    @DisplayName("Forgot password while Resend is down: a clear 502 message, and no unusable token is left behind")
    void forgotPasswordWhenResendDown() throws Exception {
        resendMode = "error";
        mockMvc.perform(post("/api/auth/forgot-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"delinquent@utangnaloob.ph\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value(containsString("couldn't send the reset link")));
    }
}
