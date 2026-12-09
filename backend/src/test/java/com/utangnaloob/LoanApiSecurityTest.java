package com.utangnaloob;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.utangnaloob.dto.LoanRequestDto;
import com.utangnaloob.dto.PaymentRequestDto;
import com.utangnaloob.entity.AmortizationSchedule;
import com.utangnaloob.entity.LoanDisbursement;
import com.utangnaloob.entity.User;
import com.utangnaloob.repository.LoanDisbursementRepository;
import com.utangnaloob.repository.UserRepository;
import com.utangnaloob.service.LendingService;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Core feature (cash loans and repayments) through the real HTTP layer: validation, authentication,
 * authorisation, ownership checks, business-rule conflicts and the shape of error responses.
 */
@SpringBootTest(properties = {
        "smtp.username=", "smtp.password=",
        "utangnaloob.app.jwtSecret=" + LoanApiSecurityTest.TEST_JWT_SECRET,
        "stripe.secret.key=",
        "paymongo.secret.key=",
        "payment.webhook.secret=",
        "brevo.api.key=",
        "resend.api.key=",
        "twilio.account.sid=",
        "twilio.auth.token=",
        "twilio.from.number=",
        "cloudinary.cloud-name="
})
@AutoConfigureMockMvc
@ActiveProfiles("h2")
@Transactional
class LoanApiSecurityTest {

    static final String TEST_JWT_SECRET =
            "test-only-jwt-secret-for-utangnaloob-loan-api-security-tests-0123456789abcdef";

    private static final String BORROWER = "borrower@utangnaloob.ph";
    private static final String DELINQUENT = "delinquent@utangnaloob.ph";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private LoanDisbursementRepository loanRepository;
    @Autowired private LendingService lendingService;

    private String login(String email, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("email", email, "password", password))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("token").asText();
    }

    private String loanJson(String amount, int months, String frequency) throws Exception {
        LoanRequestDto dto = new LoanRequestDto();
        dto.setAmount(new BigDecimal(amount));
        dto.setInstallmentTermMonths(months);
        dto.setRepaymentFrequency(frequency);
        dto.setDisbursementChannel("GCASH");
        return objectMapper.writeValueAsString(dto);
    }

    private LoanDisbursement loanOf(String email) {
        User user = userRepository.findByEmail(email).orElseThrow();
        return loanRepository.findByUserIdOrderByDisbursedAtDesc(user.getId()).get(0);
    }

    @Test
    @DisplayName("200: a verified borrower gets a loan back as a DTO, without user or password fields")
    void validLoanRequestReturnsLoanDto() throws Exception {
        String token = login(BORROWER, "Borrower@123");

        MvcResult res = mockMvc.perform(post("/api/borrower/loans/request")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loanJson("3000.00", 3, "MONTHLY")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.loanReferenceNo").isNotEmpty())
                .andExpect(jsonPath("$.principalAmount").value(3000.00))
                .andExpect(jsonPath("$.installments.length()").value(3))
                .andExpect(jsonPath("$.user").doesNotExist())
                .andReturn();

        String body = res.getResponse().getContentAsString();
        assertFalse(body.contains("password"), "Loan response must not expose credentials");
        assertFalse(body.contains(BORROWER), "Loan response must not embed the user record");
    }

    @Test
    @DisplayName("400: invalid loan request returns field errors in the standard error shape")
    void invalidLoanRequestReturns400WithFieldErrors() throws Exception {
        String token = login(BORROWER, "Borrower@123");

        mockMvc.perform(post("/api/borrower/loans/request")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\": 50, \"installmentTermMonths\": 9, \"repaymentFrequency\": \"YEARLY\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.path").value("/api/borrower/loans/request"))
                .andExpect(jsonPath("$.fieldErrors.amount").exists())
                .andExpect(jsonPath("$.fieldErrors.installmentTermMonths").exists())
                .andExpect(jsonPath("$.fieldErrors.repaymentFrequency").exists())
                .andExpect(jsonPath("$.trace").doesNotExist());

        // Business rule (FR-014): monthly loans need at least 2 installments
        mockMvc.perform(post("/api/borrower/loans/request")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loanJson("2000.00", 1, "MONTHLY")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("2 to 6 installments")));

        // Malformed JSON is a 400 too, not a 500
        mockMvc.perform(post("/api/borrower/loans/request")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("not valid JSON")));
    }

    @Test
    @DisplayName("401: no token, a forged token and an expired token are all rejected with JSON")
    void unauthenticatedRequestsReturn401() throws Exception {
        mockMvc.perform(get("/api/borrower/loans"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.message").value("Please sign in to continue."));

        mockMvc.perform(get("/api/borrower/loans").header("Authorization", "Bearer not.a.jwt"))
                .andExpect(status().isUnauthorized());

        String expired = Jwts.builder()
                .subject(BORROWER)
                .issuedAt(new Date(System.currentTimeMillis() - 3_600_000))
                .expiration(new Date(System.currentTimeMillis() - 60_000))
                .signWith(Keys.hmacShaKeyFor(TEST_JWT_SECRET.getBytes(StandardCharsets.UTF_8)))
                .compact();
        mockMvc.perform(get("/api/borrower/loans").header("Authorization", "Bearer " + expired))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Your session has expired. Please sign in again."));
    }

    @Test
    @DisplayName("401: a locked account's existing token stops working and it cannot refresh")
    void lockedAccountLosesAccess() throws Exception {
        String borrowerToken = login(BORROWER, "Borrower@123");
        String adminToken = login("admin@utangnaloob.ph", "Admin@123");
        Long borrowerId = userRepository.findByEmail(BORROWER).orElseThrow().getId();

        mockMvc.perform(patch("/api/admin/users/" + borrowerId + "/toggle-status")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountStatus").value("LOCKED"));

        mockMvc.perform(get("/api/borrower/loans").header("Authorization", "Bearer " + borrowerToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value(containsString("deactivated")));

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("email", BORROWER, "password", "Borrower@123"))))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("403: a borrower cannot call admin or underwriter endpoints (role checked in the backend)")
    void borrowerCannotUseStaffEndpoints() throws Exception {
        String token = login(BORROWER, "Borrower@123");

        mockMvc.perform(get("/api/admin/users").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));

        mockMvc.perform(post("/api/underwriter/review/1")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"VERIFIED\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("403: changing the loan ID cannot pay, view or open another borrower's loan or checkout")
    void cannotAccessAnotherBorrowersRecords() throws Exception {
        String borrowerToken = login(BORROWER, "Borrower@123");
        String delinquentToken = login(DELINQUENT, "Borrower@123");
        LoanDisbursement othersLoan = loanOf(DELINQUENT);
        AmortizationSchedule othersInstallment = othersLoan.getInstallments().get(0);

        PaymentRequestDto pay = new PaymentRequestDto();
        pay.setLoanId(othersLoan.getId());
        pay.setInstallmentId(othersInstallment.getId());
        pay.setAmount(new BigDecimal("100.00"));
        pay.setPaymentMethod("GCASH");

        mockMvc.perform(post("/api/borrower/payments/checkout-session")
                        .header("Authorization", "Bearer " + borrowerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(pay)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false));

        // The owner creates a checkout session; the other borrower cannot open it by its ID
        MvcResult own = mockMvc.perform(post("/api/borrower/payments/checkout-session")
                        .header("Authorization", "Bearer " + delinquentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(pay)))
                .andExpect(status().isOk())
                .andReturn();
        String sessionId = objectMapper.readTree(own.getResponse().getContentAsString()).get("sessionId").asText();

        mockMvc.perform(get("/api/public/checkout/" + sessionId).header("Authorization", "Bearer " + borrowerToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/public/checkout/" + sessionId + "/complete")
                        .header("Authorization", "Bearer " + borrowerToken))
                .andExpect(status().isForbidden());

        // A borrower's own lists never contain someone else's loans
        mockMvc.perform(get("/api/borrower/loans").header("Authorization", "Bearer " + borrowerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", not(org.hamcrest.Matchers.hasItem(othersLoan.getId().intValue()))));
    }

    @Test
    @DisplayName("404: paying a loan that does not exist returns a JSON 404, not a 500")
    void unknownLoanReturns404() throws Exception {
        String token = login(BORROWER, "Borrower@123");
        PaymentRequestDto pay = new PaymentRequestDto();
        pay.setLoanId(987654L);
        pay.setAmount(new BigDecimal("100.00"));
        pay.setPaymentMethod("GCASH");

        mockMvc.perform(post("/api/borrower/payments/checkout-session")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(pay)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value(containsString("Loan not found")));

        mockMvc.perform(get("/api/borrower/no-such-endpoint").header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("409: the same loan submitted twice, and paying an already-paid installment, are conflicts")
    void duplicateSubmissionsReturn409() throws Exception {
        String token = login(BORROWER, "Borrower@123");
        String body = loanJson("2500.00", 2, "MONTHLY");

        mockMvc.perform(post("/api/borrower/loans/request").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/borrower/loans/request").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.message").value(containsString("was just disbursed")));

        // Pay the first installment directly, then try to start a checkout for it again
        LoanDisbursement loan = loanOf(BORROWER);
        AmortizationSchedule first = loan.getInstallments().get(0);
        PaymentRequestDto pay = new PaymentRequestDto();
        pay.setLoanId(loan.getId());
        pay.setInstallmentId(first.getId());
        pay.setAmount(first.getTotalDue());
        pay.setPaymentMethod("GCASH");
        lendingService.processPayment(BORROWER, pay, "127.0.0.1");

        mockMvc.perform(post("/api/borrower/payments/checkout-session")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(pay)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(containsString("already marked as PAID")));
    }

    @Test
    @DisplayName("Lists are paginated and return DTOs: page size, total-count headers, no nested user records")
    void listsArePaginatedDtos() throws Exception {
        String token = login(BORROWER, "Borrower@123");
        lendingService.requestLoan(BORROWER, objectMapper.readValue(loanJson("1500.00", 2, "MONTHLY"), LoanRequestDto.class), "127.0.0.1");
        lendingService.requestLoan(BORROWER, objectMapper.readValue(loanJson("1600.00", 2, "MONTHLY"), LoanRequestDto.class), "127.0.0.1");

        MvcResult res = mockMvc.perform(get("/api/borrower/loans?page=0&size=1").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Page-Size", "1"))
                .andExpect(jsonPath("$.length()").value(1))
                .andReturn();
        assertTrue(Integer.parseInt(res.getResponse().getHeader("X-Total-Count")) >= 2);

        mockMvc.perform(get("/api/borrower/loans?size=500").header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());

        MvcResult payments = mockMvc.perform(get("/api/borrower/loans/payments").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode list = objectMapper.readTree(payments.getResponse().getContentAsString());
        for (JsonNode p : list) {
            assertFalse(p.has("user"), "Payment entries must not embed the user");
            assertFalse(p.has("loan"), "Payment entries reference the loan by id only");
        }

        mockMvc.perform(get("/api/borrower/notifications").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].messageBody").doesNotExist())
                .andExpect(jsonPath("$[0].errorMessage").doesNotExist());
    }

    @Test
    @DisplayName("CORS: only the configured frontend origins are allowed")
    void corsAllowsOnlyFrontendOrigin() throws Exception {
        mockMvc.perform(options("/api/borrower/loans")
                        .header("Origin", "http://localhost:3000")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:3000"));

        mockMvc.perform(options("/api/borrower/loans")
                        .header("Origin", "https://evil.example")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }
}
