# Telecom Billing Dashboard

One repository with two apps:

- `backend/` — Java 21 Spring Boot API (Maven Wrapper)
- `frontend/` — React dashboard (Vite, JavaScript)

Issued bills use mock data. Razorpay payment records use PostgreSQL.

## Run the backend (WSL)

From the repository root:

```bash
cd backend
./mvnw spring-boot:run
```

The API listens on http://localhost:8080.

## Run the frontend (WSL)

From the repository root:

```bash
cd frontend
npm install
npm run dev
```

The dashboard is served at http://localhost:5173.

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
