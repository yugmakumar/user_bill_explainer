# System Architecture

The dashboard has two parts. A React app in the browser handles display and PDF export. A Spring Boot API owns every rule: who may see a bill, how charges are calculated, what is sent to OpenAI, and when a payment counts as settled. The browser talks only to the API, except for the Razorpay Checkout window.

## System Diagram

```mermaid
flowchart LR
  subgraph Browser["Browser: React 19 + Vite"]
    Pages["Login.jsx · Dashboard.jsx · PayNow.jsx"]
    Api["api/bills.js<br/>fetch · CSRF header · trace ID"]
    Pdf["billPdf.js<br/>PDF via pdf-lib"]
    Pages --> Api
    Pages --> Pdf
  end

  subgraph Backend["Spring Boot API: Java 21, HTTPS :8080"]
    Sec["RequestIdFilter + Spring Security<br/>form login · session cookie · CSRF · BILL_GRANT"]
    subgraph Controllers
      BC[BillController]
      DC[DashboardController]
      UC[UserController]
      CC[CsrfController]
      PC[PaymentController]
    end
    subgraph Services
      BS[BillingServiceImpl]
      DS[DashboardService]
      US[UserDetailsServiceImpl]
      PS[PaymentServiceImpl]
      ES[ExplanationServiceImpl]
      RG[RazorpayGateway]
    end
    subgraph Repositories["Repositories: Spring JDBC"]
      BR[BillingRepositoryImpl]
      PR[PlanRepository]
      UR[UserRepository]
      PayR[PaymentRepository]
      ER[BillExplanationRepository]
    end
  end

  DB[("PostgreSQL<br/>telcom_billing")]
  OAI["OpenAI API<br/>Chat Completions · Moderations"]
  RZP["Razorpay<br/>Checkout · Orders API · Webhooks"]

  Api -- "HTTPS /api<br/>(Vite proxy in dev)" --> Sec
  Sec --> Controllers
  BC --> BS
  DC --> DS
  UC --> US
  UC --> BS
  PC --> PS
  BS --> ES
  PS --> RG
  BS --> BR & PR & PayR & ER
  DS --> BR & PR
  US --> UR
  PS --> BR & PayR
  ES --> BR & ER
  Repositories -- JDBC --> DB
  ES -- "bill amounts only" --> OAI
  RG -- "create order · fetch payment" --> RZP
  Pages -. "opens Checkout" .-> RZP
  RZP -. "signed webhook<br/>no session, no CSRF" .-> PC
```

| Part | What it does |
| --- | --- |
| Frontend | React 19 app built with Vite. In development, Vite serves HTTPS on port 5173 and forwards `/api` and `/logout` to the backend, so the browser sees one origin and the session cookie stays first-party. Bill PDFs are built in the browser. |
| Security gate | `RequestIdFilter` adds `X-Request-ID` to every response and puts the request ID, plus the client's `X-Client-Trace-ID`, into the log context. Spring Security then applies form login, a `Secure`, `HttpOnly`, `SameSite=Lax` session cookie, and SPA-style CSRF tokens. Admin routes need the `BILL_GRANT` authority, which the `ADMIN` role grants (`RolePermissions`). |
| Controllers | Map routes and read the signed-in user's email. They hold no business rules. |
| Services | Hold the business rules: charge calculation, bill revisions, ownership checks, explanations, and payments. |
| Repositories | Run plain SQL through Spring's `JdbcClient`. There is no ORM. |
| Configuration | `application.yml`, plus an optional `backend/.env` for database, OpenAI, and Razorpay secrets. |

## Bill Explanation

Generating a bill saves a new revision first, so an OpenAI failure never blocks the bill. The explanation runs next, and every attempt is stored, whether it passed or failed.

```mermaid
flowchart LR
  A["Bill revision saved<br/>BillingServiceImpl"] --> B["Build prompt<br/>month, currency, total, charges"]
  B --> C["Chat completion<br/>gpt-5.4-mini, 30 s timeout"]
  C --> D{PII check}
  D --> E{Number check}
  E --> F["Save attempt<br/>pending moderation"]
  F --> G{Moderation}
  G --> H["SUCCESS"]
  C -- error --> X["Attempt saved as FAILED<br/>with error code"]
  D -- found --> X
  E -- unsupported figure --> X
  G -- flagged --> X
```

- The prompt (`ExplanationPrompt`) carries only the billing month, currency, total, and charge amounts. When last month's bill for the same plan exists, its amounts are added for comparison. No name, phone number, or email is sent.
- `PiiChecker` rejects text that contains personal details. `NumberChecker` rejects text that mentions a figure not found in the bill.
- Moderation uses `omni-moderation-latest`. Each attempt in `bill_explanation_attempts` records the prompt version, model, PII-check version, and moderation model.
- Viewing a bill only reads the newest successful explanation for that bill ID and never calls OpenAI. To retry a failed explanation, an admin generates the bill again. This saves a new revision with its own bill ID (`…-R2`) and explains it from scratch.

## Payment

A bill is marked paid only after the backend checks the result with Razorpay itself.

```mermaid
sequenceDiagram
  actor U as Customer
  participant B as Browser (PayNow.jsx)
  participant API as Spring Boot API
  participant DB as PostgreSQL
  participant RZ as Razorpay

  U->>B: Pay Now
  B->>API: POST /api/v1/bills/{billId}/payments
  API->>DB: claim: insert pending payments row
  API->>DB: lock the row (SELECT ... FOR UPDATE)
  API->>RZ: find order by receipt, or create one
  RZ-->>API: order_id
  API->>DB: save razorpay_order_id
  API-->>B: orderId, amount, currency, keyId
  B->>RZ: open Checkout with order_id
  U->>RZ: pay
  RZ-->>B: order_id, payment_id, signature
  B->>API: POST /api/v1/payments/confirm
  API->>API: verify HMAC signature
  API->>RZ: fetch payment
  API->>DB: check order, amount, currency, status, then mark succeeded
  API-->>B: succeeded
  RZ--)API: webhook payment.captured (signed)
  API->>DB: mark succeeded if still pending
```

- **Order before payment.** The order fixes the amount and currency at Razorpay before the browser is involved. Its ID is saved on the `payments` row, so the signature and the webhook can be matched to the bill.
- **Reuse instead of duplicates.** The `payments` row is committed before the order is created, and its receipt (`telcom_bill_<payment_id>`) stays the same. A retry, a double click, or a restart after a crash finds the existing order instead of creating a second one. The `payments_active_bill` index allows one pending or succeeded payment per bill. `PaymentConcurrencyTests` covers concurrent requests.
- **Signature check.** Checkout signs `order_id|payment_id` with the key secret. The backend recomputes this against the order ID it saved, not the one the browser sent. The webhook body is signed with the separate webhook secret.
- **Webhook.** The route needs no session and skips CSRF, because its signature takes their place. It settles the bill even if the customer closes the browser before confirming.

## Endpoints

| Method | Path | Handled by | Access |
| --- | --- | --- | --- |
| GET | `/api/csrf` | CsrfController | Public |
| POST | `/api/login` | Spring Security form login | Public |
| POST | `/logout` | Spring Security | Signed in |
| GET | `/api/me` | UserController | Signed in |
| GET | `/api/v1/me/plans` | UserController | Signed in |
| GET | `/api/v1/me/dashboard` | DashboardController | Signed in |
| GET | `/api/v1/me/bills/latest` | BillController | Signed in, own bills |
| GET | `/api/v1/me/bills/history` | BillController | Signed in, own bills |
| GET | `/api/v1/me/bills/{month}` | BillController | Signed in, own bills |
| GET | `/api/v1/plans/{planId}` | BillController | Signed in |
| POST | `/api/v1/bills/{month}/generate` | BillController | `BILL_GRANT` |
| GET | `/api/v1/users/active` | UserController | `BILL_GRANT` |
| GET | `/api/v1/users/{userId}/plans` | UserController | `BILL_GRANT` |
| POST | `/api/v1/bills/{billId}/payments` | PaymentController | Signed in, own bill |
| POST | `/api/v1/payments/confirm` | PaymentController | Signed in |
| POST | `/api/v1/payments/webhook` | PaymentController | Public, Razorpay signature, no CSRF |

## Service Dependencies

| Component | Depends on | Responsibility |
| --- | --- | --- |
| BillingServiceImpl | BillingRepository, PlanRepository, PaymentRepository, BillExplanationRepository, ExplanationService, UserDetailsServiceImpl, Clock | Calculates charges from the plan and daily usage, saves bill revisions, shows estimates for open cycles, and adds the explanation and paid status |
| DashboardService | UserDetailsServiceImpl, PlanRepository, BillingRepository | Latest bill summary for each active plan |
| PaymentServiceImpl | UserDetailsServiceImpl, BillingRepository, PaymentRepository, RazorpayGateway, TransactionOperations | Checks ownership, creates or reuses orders, verifies and settles payments |
| ExplanationServiceImpl | OpenAIClient, BillExplanationRepository, BillingRepository, ExplanationPrompt, PiiChecker, NumberChecker | Drafts, checks, and moderates the explanation, comparing with the previous month |
| UserDetailsServiceImpl | UserRepository, RolePermissions | Loads users for login and maps roles to authorities |
| RazorpayGateway | RazorpayClient | Orders, payment lookups, and Checkout and webhook signature checks |

## Data Model

```mermaid
erDiagram
  app_user ||--o{ user_plan : has
  plans ||--o{ user_plan : "assigned in"
  app_user ||--o{ daily_usage : records
  plans ||--o{ daily_usage : "billed under"
  app_user ||--o{ bills : receives
  bills ||--o{ bill_explanation_attempts : "explained by"
  bills ||--o{ payments : "paid by"
```

- Each row in `bills` holds the whole `Bill` object as `jsonb`: plan rates, usage, and charges as they were when it was issued. PostgreSQL derives `bill_id`, `user_id`, `billing_month`, `revision`, and `plan_id` as generated columns, with one unique key across user, plan, month, and revision. Generating a month again adds a new revision instead of changing a row.
- `payments` is linked to `bills` by `bill_id`. The foreign key is not active yet: it is commented out at the end of `billing.sql`, to be added once existing payment bill IDs are reconciled.
- On a fresh database, run [billing.sql](../backend/sql/billing.sql), then [payments.sql](../backend/sql/payments.sql). The other scripts in `backend/sql/` are migrations and sample data.
