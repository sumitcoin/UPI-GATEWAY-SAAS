# UPI Gateway SaaS

This repository contains the Spring Boot and React migration of the UPI Gateway SaaS sandbox order workflow and merchant onboarding. Create and simulate test payments, register a merchant, and approve or reject registrations from an admin account.

| Component | Technology |
| --- | --- |
| Backend | Spring Boot, Java 17+, Maven, and MySQL 8.4 |
| Frontend | React, Vite, and Node.js 22 with npm |

## Run locally

Install a JDK, Maven 3.9+, Node.js 22, and Docker with Compose. Open two PowerShell terminals at the repository root.

In the backend terminal, create the local MySQL database and start Spring Boot. The example writes random MySQL passwords to an ignored `.env` file if it does not already exist.

```powershell
if (!(Test-Path -LiteralPath .env)) {
    @(
        "GATEWAY_DB_PASSWORD=$([guid]::NewGuid().ToString('N'))"
        "GATEWAY_DB_ROOT_PASSWORD=$([guid]::NewGuid().ToString('N'))"
    ) | Set-Content -LiteralPath .env -Encoding ascii
}
docker compose up -d --wait mysql
$db = Get-Content -LiteralPath .env -Raw | ConvertFrom-StringData
$env:GATEWAY_DB_PASSWORD = $db.GATEWAY_DB_PASSWORD
$env:SPRING_PROFILES_ACTIVE = 'mysql'
$env:GATEWAY_API_KEY = 'test_key_local'
$env:GATEWAY_API_SECRET = [guid]::NewGuid().ToString('N')
$env:GATEWAY_API_SECRET
Set-Location backend
mvn spring-boot:run
```

In the frontend terminal, install dependencies and start React.

```powershell
Set-Location frontend
npm ci
npm run dev
```

Open [http://localhost:5173](http://localhost:5173) and enter the credentials from the backend terminal. Create an order with a unique client reference and an INR amount, then follow **Open sandbox checkout**. After simulating an outcome, return to **Look up order** and enter the same credentials and client reference.

The backend listens on `127.0.0.1:8080`, and Vite proxies `/api` to it. Docker creates the `upi_gateway` database and persists it in the Compose volume. Spring Boot applies the MySQL schema at startup. Set `GATEWAY_DB_URL`, `GATEWAY_DB_USER`, and `GATEWAY_DB_PASSWORD` to use an existing MySQL server. Set `GATEWAY_CHECKOUT_BASE_URL` if the frontend uses a different origin. Sandbox order creation and lookup require both sandbox credential variables.

The default profile still supports embedded H2 in `backend/data/` for isolated development. The MySQL database starts fresh under the current migration scope.

## Merchant portal

To create the first administrator, set `GATEWAY_ADMIN_EMAIL` and `GATEWAY_ADMIN_PASSWORD` in the backend terminal before starting Spring Boot. Use a unique password with at least 12 characters and at most 72 UTF-8 bytes. Bootstrap creates an administrator for the configured email once. Reusing the same email on startup leaves its existing password in place. Keep the password out of Git.

Open [the merchant portal](http://localhost:5173/portal) and select **Register as a merchant**. In a separate browser session, sign in as the administrator and approve or reject the pending merchant. Pending and rejected merchants cannot sign in. Approved merchants can sign in and view their account status. Each review records the administrator, decision, and timestamp.

Portal sign-in uses a server-side session. For scripting, first fetch `GET /api/portal/csrf`, retain the session cookie, and send the returned token header with writes. Fetch a fresh token after signing in or signing out. The sandbox order API continues to use its configured API credentials.

## Manual billing

Set `GATEWAY_BILLING_INSTRUCTIONS` before starting Spring Boot to enable invoice requests. The instructions are visible to approved merchants. Administrators can create monthly or yearly INR plans in the portal. Merchant invoices snapshot the plan name, interval, and price in integer paise and allow one open invoice per merchant.

Merchants submit a payment reference for review. An administrator checks the bank record and enters the verified amount and evidence reference before approving. Approval requires an exact amount match and records the review and subscription paid-through date in the same transaction. Rejected references can be replaced, and an invoice awaiting a reference can be cancelled.

This billing stage covers manual invoice settlement. Laravel tax calculations, PDF invoices and receipts, credit notes, reconciliation, reminders, and subscription entitlement enforcement are still pending.

## Manual UPI checkout

Set `GATEWAY_LIVE_ENABLED=true` before starting Spring Boot to expose the manual UPI workflow. An approved merchant can register a UPI payee account, create an INR order, and share its checkout URL. Set `GATEWAY_CHECKOUT_BASE_URL` to the frontend origin used by customers. The checkout opens the customer's UPI app with the payee and order amount. The customer enters the 12-digit UTR from that app.

The order remains in review until an administrator verifies the transfer against the payee's bank record. The reviewer enters the exact credited amount and a bank evidence reference. The checkout stops accepting new references after 30 minutes. A submitted reference remains available for review after expiry.

This workflow uses manual bank verification. Hosted Paytm and PhonePe checkout and automated provider status verification are still pending. The integration test exercises order creation, UPI link generation, UTR submission, and admin settlement with synthetic data.

## Sandbox API

| Method and path | Purpose |
| --- | --- |
| `GET /api/health` | Check whether the application is running |
| `POST /api/v1/orders` | Create an order using `client_order_id` and `amount` |
| `GET /api/v1/orders/{reference}` | Look up an order by gateway order ID or client reference |
| `GET /api/sandbox/pay/{id}` | Read a sandbox checkout by its generated order ID |
| `POST /api/sandbox/pay/{id}/simulate` | Submit a simulated `outcome` |

The merchant order endpoints require the `X-Api-Key` and `X-Api-Secret` headers. The create response includes `data.order_id` and `data.payment_url`.

```powershell
$headers = @{
    'X-Api-Key' = $env:GATEWAY_API_KEY
    'X-Api-Secret' = $env:GATEWAY_API_SECRET
}
$order = Invoke-RestMethod -Method Post -Headers $headers `
    -Uri http://127.0.0.1:8080/api/v1/orders -ContentType application/json `
    -Body (@{ client_order_id = 'purchase_001'; amount = '125.50' } | ConvertTo-Json)
$order.data.payment_url
```

The amount must be between ₹1 and ₹100,000 with at most two decimal places. Duplicate client references return HTTP 409. Test orders expire after 30 minutes.

Supported outcomes are `success`, `failed`, `pending`, `expired`, `timeout`, and `invalid_reference`. A simulated timeout returns HTTP 504 and records the attempt while the order stays pending. An invalid reference returns HTTP 422 and allows another attempt. Each order can record one simulation.

## Sandbox webhooks

Recorded simulations save a webhook event to a durable outbox in the same transaction as the order update. The event types are `order.paid`, `order.failed`, `order.pending`, `order.expired`, and `order.timeout`. To start delivery, set `GATEWAY_WEBHOOK_ENABLED=true`, `GATEWAY_WEBHOOK_URL` to an HTTPS receiver you control, and `GATEWAY_WEBHOOK_SECRET` to a signing secret before starting Spring Boot. Enabling delivery also sends outstanding events from previous runs against that database.

The receiver should compute HMAC-SHA256 over the Unix timestamp, a dot, and the raw request body. Compare the hex result to the `v1` field in `X-Signature`, check the `t` field for freshness, and deduplicate using `X-Event-Id`. A 2xx response acknowledges delivery. Failed requests are retried with backoff for up to eight attempts. Delivery uses one server-configured receiver for the sandbox.

### Live merchant webhooks

Approving a manual UPI order records an `order.paid` webhook with `data.environment` set to `live`. The order update and event are written in one transaction. To route these events, set `GATEWAY_WEBHOOK_ENABLED=true` and provide a JSON object in `GATEWAY_WEBHOOK_MERCHANTS`. Each key is the merchant UUID returned by `GET /api/portal/me`, with an HTTPS receiver URL and unique signing secret for that merchant.

```json
{
  "f6d8d285-12ae-4e63-a55a-0fb3393933b7": {
    "url": "https://merchant.example/webhooks/upi",
    "secret": "replace-through-your-secret-config"
  }
}
```

Events wait in the outbox until their merchant has a configured receiver. Both live and sandbox events use the signature and retry rules above. The server operator configures all destinations.

## Verification

Run the default H2 integration tests and frontend build from a fresh PowerShell terminal at the repository root.

```powershell
mvn -f backend/pom.xml test
npm --prefix frontend ci
npm --prefix frontend run build
```

To run the integration tests against MySQL, set `SPRING_PROFILES_ACTIVE=mysql` and point `GATEWAY_TEST_DB_URL` at a separate empty test database. Supply its user and password through the MySQL profile variables. The tests create synthetic orders, registrations, and invoices.

## Migration status

The Laravel source in `Existing Project/UPI-Gateway-saas-main/` is a local migration reference and is excluded from version control in this repository. The Spring Boot application uses a fresh MySQL database as requested.

Hosted Paytm and PhonePe, payment account rotation and limits, the remaining billing and subscription features, and merchant-managed webhook settings and delivery history still need to be ported. These apps are at the local development and staging stage.
