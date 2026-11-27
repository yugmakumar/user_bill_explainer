# Telecom Billing Dashboard

One repository with two apps:

- `backend/` — Java 21 Spring Boot API (Maven Wrapper)
- `frontend/` — React dashboard (Vite, JavaScript)

Issued bills use mock data. Razorpay payment records use PostgreSQL.

## Set up local HTTPS (WSL)

Spring Boot and Vite both read `~/.certs/localhost.pem` (certificate) and
`~/.certs/localhost-key.pem` (private key). Before starting either app, place a
certificate valid for both `localhost` and `127.0.0.1` at those paths and trust
its issuing CA in the browser you use for the dashboard. If you browse from
Windows, the CA must be trusted there too.

Vite serves the dashboard over HTTPS and proxies `/api` and `/logout` to
`https://127.0.0.1:8080`. It verifies the backend using the local certificate.

## Run the backend (WSL)

From the repository root:

```bash
cd backend
./mvnw spring-boot:run
```

The API listens on https://localhost:8080.

## Run the frontend (WSL)

From the repository root:

```bash
cd frontend
npm install
npm run dev
```

Open the dashboard at https://localhost:5173.

## Authentication and authorization

Sign in at `/login` with the email and password of an enabled account. The form
fetches a CSRF token from `GET /api/csrf` and submits it with the credentials to
`POST /api/login`. Spring Security checks the stored password hash and uses a
session cookie marked `Secure`, `HttpOnly`, and `SameSite=Lax`. After sign-in,
the frontend copies the `XSRF-TOKEN` cookie into the `X-XSRF-TOKEN` header for
POST requests, including `POST /logout` to end the session.

- Signed-in users can view their own bills, request explanations for issued bills, and pay their bills.
- Spring Security resolves permissions at sign-in. The `ADMIN` role grants `BILL_GRANT`, which the backend requires for `POST /api/v1/me/bills/{month}/generate`. The dashboard reads the session permissions from `GET /api/me` to decide whether to show the generation control.
- The Razorpay webhook accepts requests without a user session or CSRF token. The backend verifies the `X-Razorpay-Signature` header using the webhook secret.

## AI bill explanations

Set `OPENAI_API_KEY` in `backend/.env` or the backend environment to enable
explanations. The backend calculates and saves the bill, then asks OpenAI for
a two-sentence explanation using only the billing month, currency, total, plan
fee, and charges for extra data, calls, and roaming. The default model is
`gpt-5.4-mini`, configured by `billing.explanation.model` in
`backend/src/main/resources/application.yml`.

The backend checks the generated text for personal identifiers, then submits it
to OpenAI's `omni-moderation-latest`. Only explanations that pass both checks
are shown. If the key is missing or generation fails, the issued bill remains
available. A signed-in user can retry with `POST /api/v1/me/bills/{month}/explanation`.
If a successful explanation already exists, the backend reuses it.

## Verify a build (WSL)

```bash
cd backend
./mvnw verify
```

```bash
cd frontend
npm install
npm run build
```

## Razorpay backend

Run [the payment schema](backend/sql/payments.sql) in the billing database before starting the backend.
Set `RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET` and `RAZORPAY_WEBHOOK_SECRET` in `backend/.env`.
Use matching Razorpay test or live credentials, enable automatic capture, and configure the
`payment.captured` webhook with the same webhook secret.

- `POST /api/v1/bills/{billId}/payments` takes no body. Retries use the bill ID to resume the same
  pending order or return the completed payment, including from another browser.
  The response includes the order ID, public key ID, currency, amount in subunits and status.
  Open Checkout only for a pending order.
- `POST /api/v1/payments/confirm` accepts the three Checkout response fields
  `razorpay_order_id`, `razorpay_payment_id` and `razorpay_signature` as JSON.
  Authorization remains pending until capture. Failed Checkout attempts can retry on the same order.
- `POST /api/v1/payments/webhook` receives signed Razorpay events. Capture updates the payment
  once, including when the browser closes before confirmation. Issued bill reads use this payment status.

The optional PostgreSQL concurrency test uses `PAYMENT_TEST_JDBC_URL`, `PAYMENT_TEST_DB_USER`
and `PAYMENT_TEST_DB_PASSWORD` for a dedicated test database with permission to create schemas.
