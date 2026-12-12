# UPI Gateway SaaS

This repository contains the Spring Boot and React migration of the UPI Gateway SaaS sandbox order workflow. Create a test order, open its hosted sandbox checkout, simulate a payment outcome, and look up the result.

| Component | Technology |
| --- | --- |
| Backend | Spring Boot, Java 17+, Maven, and an embedded H2 database |
| Frontend | React, Vite, and Node.js 22 with npm |

## Run locally

Install a JDK, Maven 3.9+, and Node.js 22. Open two PowerShell terminals at the repository root.

In the backend terminal, set sandbox credentials and start Spring Boot.

```powershell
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

The backend listens on `127.0.0.1:8080`. Vite proxies `/api` to that address. H2 saves orders in `backend/data/` when launched as shown. Set `GATEWAY_CHECKOUT_BASE_URL` if the frontend runs at a different origin. Order creation and lookup are disabled until both credential variables are configured.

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

## Verification

```powershell
mvn -f backend/pom.xml test
npm --prefix frontend ci
npm --prefix frontend run build
```

## Migration status

This milestone supports one configured sandbox merchant and stores newly created test orders in H2. The Laravel source in `Existing Project/UPI-Gateway-saas-main/` is a local migration reference and is excluded from version control in this repository.

Live UPI, Paytm and PhonePe, merchant onboarding and account management, billing and subscriptions, administration, per-merchant and live webhook delivery, and migration of existing Laravel data still need to be ported. The Java and React apps are for local sandbox testing at this stage.
