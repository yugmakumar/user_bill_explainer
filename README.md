# Telecom Billing Dashboard

## 1. Application Overview

The dashboard helps telecom customers understand and pay their bills. It shows how the plan fee, extra data, extra call minutes, and roaming add up to the total. Customers can also see how their spending changes from month to month.

## 2. Live Demo

When the ngrok tunnel is running, sign in with the demo account. [Open the demo](https://unaired-bartender-radiantly.ngrok-free.dev)

- **Username** `amit@example.com`
- **Password** `amit`

To try it on your own computer, follow section 7 and open the [local dashboard](https://localhost:5173).

## 3. Key Features

- See the latest bill, its payment status, and a breakdown of each charge.
- Browse past bills, compare monthly charges, and download a bill as a PDF.
- Read a short AI explanation of an issued bill when one is available.
- Pay an issued bill through Razorpay Checkout.
- Generate a bill for a completed billing cycle if your account has permission.

## 4. Technology Stack

| Part | Technology |
| --- | --- |
| Dashboard | React, JavaScript, and Vite |
| PDF downloads | pdf-lib |
| Backend | Java 21, Spring Boot, and Maven |
| Sign-in | Spring Security |
| Data storage | PostgreSQL with Spring JDBC |
| Bill explanations | OpenAI API |
| Payments | Razorpay Checkout and the Razorpay Java SDK |

## 5. System Architecture

The React dashboard sends requests to the Spring Boot API. During local development, Vite forwards requests for `/api` and `/logout` to the backend over HTTPS.

The backend calculates charges from the customer's plan and daily usage. It stores accounts, plans, usage, issued bills, explanations, and payments in PostgreSQL. It calls OpenAI to explain a bill and Razorpay to create and check payments. Razorpay can also send payment updates directly to the backend.

For diagrams of the components, the bill explanation steps, the payment flow, and the data model, plus every endpoint and who can call it, see [System Architecture](docs/architecture.md).

## 6. Design Decisions

- **Keep the original charges.** Each issued bill stores the plan rates and usage used to calculate it. Generating the bill again creates a new revision, so the earlier figures remain available.
- **Save the bill before asking for an explanation.** Customers can still view the bill if OpenAI is unavailable. Viewing a bill shows the saved explanation, if one passed its checks, and does not call OpenAI again. To retry a failed explanation, generate the bill again. This creates a new revision with its own explanation.
- **Reuse the payment order.** If a customer closes Checkout and tries again, the backend can reopen the pending order for that bill. If payment has already succeeded, it returns the saved result.

## 7. Local Setup Instructions

You need Java 21, Node.js 22.12 or later with npm, and PostgreSQL. Run the following steps on Linux or WSL. Start each command block in the project root.

1. **Set up HTTPS.** Put a trusted local certificate at `~/.certs/localhost.pem` and its private key at `~/.certs/localhost-key.pem`. The certificate must cover both `localhost` and `127.0.0.1`. If you open the dashboard in a Windows browser, trust the issuing certificate authority in Windows too.

2. **Set up storage and a login.** Create a PostgreSQL database. The default name is `telcom_billing`. On a fresh database, run the [billing script](backend/sql/billing.sql) once, then run the [payments script](backend/sql/payments.sql). Add an enabled user with a Spring Security password hash, a plan, and daily usage for that user and plan. Use the `ADMIN` role on the account if you want to generate its first bill.

3. **Set the backend variables.** Copy the example file, then edit `backend/.env`.

   ```bash
   cp -n backend/.env.example backend/.env
   ```

   Set `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USERNAME`, and `DB_PASSWORD` for your database. Add `OPENAI_API_KEY` for bill explanations. For payments, add the Razorpay keys listed in section 9.

4. **Start the backend.** The API listens on port 8080.

   ```bash
   cd backend
   ./mvnw spring-boot:run
   ```

5. **Start the dashboard in a second terminal.** Open the local dashboard on port 5173 and sign in with the account from step 2.

   ```bash
   cd frontend
   npm ci
   npm run dev
   ```

To check the build, run `./mvnw verify` from `backend/` and `npm run build` from `frontend/`.

## 8. Security and Authentication

Customers sign in with an email address and password. Spring Security checks the stored password hash and uses a session cookie marked `Secure`, `HttpOnly`, and `SameSite=Lax`. The dashboard sends a CSRF token with actions such as signing in, starting a payment, and signing out. This helps block requests made by other sites on a customer's behalf.

Customers can view and pay only their own bills. The backend also checks the `BILL_GRANT` permission before generating a bill. The `ADMIN` role grants this permission.

The AI request includes only the billing month, currency, total, and charge amounts. Before showing an explanation, the backend checks the text for personal details and sends it to OpenAI for a content check.

## 9. Payment Gateway Integration

For local testing, set `RAZORPAY_KEY_ID` and `RAZORPAY_KEY_SECRET` to a matching pair of test keys. Enable automatic capture in Razorpay. Set up a webhook for the `payment.captured` event at your public HTTPS address followed by `/api/v1/payments/webhook`. Use the same webhook secret in Razorpay and in `RAZORPAY_WEBHOOK_SECRET` on the backend.

1. The customer selects **Pay Now**. The backend checks who owns the bill and creates or reuses a Razorpay order for the full amount.
2. Razorpay Checkout handles the payment. The backend checks the signature returned by Checkout and verifies the order, amount, currency, and payment status.
3. The bill shows as paid once Razorpay confirms capture. A signed webhook can complete this step even if the customer closes the browser.

## 10. Known Limitations

- A fresh setup needs an account, a plan, and usage records. The dashboard has no sign-up screen.
- An open billing cycle can show an estimate. Only a closed cycle with usage can have an issued bill.
- Explanations and payments are available only for issued bills. Payments cover the full bill amount in one order.
