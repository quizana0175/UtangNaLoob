# Utang na Loob: Micro-Lending & Transparent Repayment Platform

Project Development Increment 1: User Accounts, Authentication, and Role-Based Dashboards.

---

## 1. System Architecture

- **Frontend**: ReactJS, Tailwind CSS, Context API for state and session management
- **Backend**: Java 17+, Spring Boot 3, Spring Security 6, JWT, BCrypt Password Hashing, Spring Data JPA
- **Database**: PostgreSQL (with embedded/H2 in-memory profile for standalone demonstration)

---

## 2. Seed Accounts for Demonstration

The database automatically seeds the following operational user accounts with pre-hashed BCrypt credentials:

| Role | Email | Password | Primary Capabilities |
| :--- | :--- | :--- | :--- |
| **System Administrator** | `admin@utangnaloob.ph` | `Admin@123` | Portfolio analytics, User role management, System financial parameter configuration, Security audit trail |
| **Credit Underwriter** | `underwriter@utangnaloob.ph` | `Underwriter@123` | Pending KYC applicant verification queue, Document inspector, Revolving credit limit allocation |
| **Active Borrower** | `borrower@utangnaloob.ph` | `Borrower@123` | Active revolving credit limit, Available spending balance, Installment calculator |
| **Pending Applicant** | `applicant@utangnaloob.ph` | `Borrower@123` | Borrower with submitted KYC documents ready for underwriter review |

---

## 3. How to Run

### Backend (Spring Boot)
Open a terminal in `backend/` and execute:

```bash
# Run with default PostgreSQL database (configured in application.properties)
mvn spring-boot:run

# Or run with the standalone H2/embedded PostgreSQL-compatible profile
mvn -Dspring-boot.run.profiles=h2 spring-boot:run
```

To run with Supabase from PowerShell, enter the database password when prompted, then start Spring Boot:

```powershell
$securePassword = Read-Host "Supabase database password" -AsSecureString
$env:SUPABASE_DB_PASSWORD = [System.Net.NetworkCredential]::new("", $securePassword).Password
mvn -Dspring-boot.run.profiles=supabase spring-boot:run
```

The Supabase profile uses the direct PostgreSQL connection with SSL. `SUPABASE_DB_URL` and `SUPABASE_DB_USER` can override the URL and username if needed. After stopping the backend, clear the password from the current terminal with `Remove-Item Env:SUPABASE_DB_PASSWORD`. Do not put database credentials in source files or commit them.

The REST API will be available at: `http://localhost:8080/api`

### Email setup (required for Forgot Password)

Password reset links are sent by email through Brevo. Without this setup, Forgot Password returns an error instead of sending a link.

1. Create a free account at brevo.com.
2. Go to **Senders, Domains & Dedicated IPs → Senders**, add the address emails should come from (your Gmail works for testing), and click the verification link Brevo sends to it.
3. Go to **SMTP & API → API Keys** and generate an API key.
4. Copy `backend/.env.example` to `backend/.env` and fill in `BREVO_API_KEY` and `BREVO_SENDER_EMAIL`. Set `FRONTEND_RESET_URL` to wherever you open the frontend.
5. Start the backend. The console should print `Brevo email is ready`. If it prints a line starting with `EMAIL DISABLED`, `EMAIL BROKEN` or `CHECK EMAIL SETUP`, follow what it says.

`backend/.env` is git-ignored, so your key never gets committed. If a reset email still doesn't arrive, check the spam folder, then look at **Transactional → Logs** in Brevo and the `notification_logs` table, which records Brevo's error for every failed email.

For local testing without email only, set `EXPOSE_RESET_TOKEN_FOR_DEV=true` to show the reset token on screen. Keep it `false` anywhere other people can reach the app, because it lets anyone reset any account's password.

### Frontend (React Application)
- Open `frontend/standalone.html` directly in any modern web browser for an immediate zero-configuration interactive demonstration.
- Or run the Vite development server in `frontend/` using `npm run dev`.
