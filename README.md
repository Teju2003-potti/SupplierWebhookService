# Multi-Tenant Supplier & Logistics Webhook Sync Service

Java 17 + Spring Boot 3.4.5 backend service for secure multi-tenant webhook ingestion, idempotent persistence, per-tenant rate limiting, OAuth2 Client Credentials token management, parallel Supplier (JSON) and Logistics (XML) enrichment, exponential retry scheduling, and Dead Letter Queue (DLQ) handling.

---

## Architecture Overview

```mermaid
flowchart LR
    Client["Tenant Webhook Caller"] -->|"POST /api/v1/webhooks/{tenantId}\nX-Event-Id + X-Signature"| Controller["WebhookController"]
    Controller --> Ingest["WebhookIngestionService"]
    Ingest -->|"1. Tenant lookup"| Secrets["TenantProperties"]
    Ingest -->|"2. Constant-time HMAC-SHA256"| Hmac["HmacVerifier"]
    Ingest -->|"3. REQUIRES_NEW + PESSIMISTIC_WRITE"| RateLimit["TenantRateLimiter"]
    Ingest -->|"4. REQUIRES_NEW + uk_tenant_event"| EventRepo["WebhookEventRepository\n(H2 / PostgreSQL)"]

    Scheduler["WebhookRetryService\n(@Scheduled)"] -->|"TX 1: Claim due events -> PROCESSING"| EventRepo
    Scheduler -->|"No DB TX held during I/O"| Enrich["WebhookEnrichmentService\n(Bounded ThreadPoolTaskExecutor)"]
    Enrich -->|"CompletableFuture #1"| SupplierClient["SupplierApiClient (JSON)"]
    Enrich -->|"CompletableFuture #2"| LogisticsClient["LogisticsApiClient (XXE-safe XML)"]
    SupplierClient --> OAuth["OAuth2AuthorizedHttpClient\n(Single 401 Retry)"]
    LogisticsClient --> OAuth
    OAuth --> TokenSvc["OAuth2TokenService\n(AtomicReference + ReentrantLock\nAdaptive Refresh)"]
    TokenSvc --> TokenClient["OAuth2TokenClient"]
    SupplierClient -->|"Dev Mock or Real API"| SupplierAPI["/mock/suppliers/{id}"]
    LogisticsClient -->|"Dev Mock or Real API"| LogisticsAPI["/mock/logistics/{id}"]
    TokenClient -->|"Dev Mock or Real IdP"| OAuthAPI["/mock/oauth/token"]
    Scheduler -->|"TX 2: Persist partial/full enrichment,\nretry backoff (2s, 4s) or DEAD_LETTER"| EventRepo
```

### Component Responsibilities

| Component | Package | Responsibility |
|---|---|---|
| `WebhookController` | `api` | Accepts raw webhook body, `X-Event-Id`, and `X-Signature`; maps ingestion outcome to HTTP `202`, `200`, `401`, `404`, or `429`. |
| `WebhookEventQueryController` | `api` | Tenant-scoped retrieval for event lists, single events, and `DEAD_LETTER` events; rejects unknown tenants with `404`. |
| `GlobalExceptionHandler` | `api` | Returns clean JSON error bodies for missing headers / bad requests / unexpected errors without leaking stack traces. |
| `HmacVerifier` | `service` | Computes `HMAC-SHA256` over raw UTF-8 payload and compares using constant-time `MessageDigest.isEqual`. |
| `TenantRateLimiter` | `service` | Fixed-window limit (`10` requests / `60s` per tenant) using `PESSIMISTIC_WRITE` row lock in an isolated `REQUIRES_NEW` transaction. |
| `WebhookIngestionService` | `service` | Validates tenant -> HMAC -> duplicate check -> tenant rate limit -> idempotent save (`uk_tenant_event` unique constraint). |
| `OAuth2TokenService` | `service.oauth` | Caches access tokens in memory with `ReentrantLock` single-flight refresh, expiry tracking, and adaptive refresh lead time (`refreshRatio` + observed fetch latency). |
| `OAuth2AuthorizedHttpClient` | `service.oauth` | Attaches Bearer tokens and retries downstream HTTP calls **once** after HTTP `401`. |
| `SupplierApiClient` | `service.enrichment` | Acquires a supplier token-bucket permit before outbound calls; validates `SupplierProfile` and classifies `404`, `429`, HTTP errors, invalid JSON, and timeouts. |
| `LogisticsApiClient` & `LogisticsXmlParser` | `service.enrichment` | Acquires a logistics token-bucket permit before outbound calls; parses `<shipment>` safely and classifies upstream `429` responses. |
| `WebhookEnrichmentService` | `service.enrichment` | Extracts `supplierId`/`shipmentId` from JSON or XML payloads and executes upstream calls concurrently on bounded `enrichmentExecutor` with overall timeout and partial-failure preservation. |
| `WebhookRetryService` | `service` | `@Scheduled` worker claiming due events in a short TX, enriching outside any DB TX, and recording `PROCESSED`, `RETRY_SCHEDULED` (`2s`, `4s`), or `DEAD_LETTER` (3 attempts) in a second short TX. |
| `MockOAuth2Controller`, `MockSupplierController`, `MockLogisticsController` | `mock` | **Simulated** local endpoints enabled only when `*.mock.enabled=true`; `SUP-429` and `SHP-429` simulate HTTP 429 with `Retry-After: 3`. |
| `TokenBucketRateLimiter` | `service.enrichment` | Per-vendor outbound token bucket; default capacity `10`, refill `5` tokens/second, independently keyed for supplier and logistics. |

---

## Technology Stack

- **Language & Runtime**: Java 17
- **Framework**: Spring Boot 3.4.5 (`web`, `data-jpa`, `validation`, `actuator`)
- **HTTP Client**: Spring `RestClient` with `SimpleClientHttpRequestFactory` timeouts
- **Databases**: H2 (in-memory local dev/test, PostgreSQL compatibility mode), PostgreSQL (production profile)
- **Testing**: JUnit 5, Mockito, `MockRestServiceServer`, `TestRestTemplate`, embedded `HttpServer`
- **Build & Packaging**: Maven, Docker, Docker Compose

---

## Prerequisites

- JDK 17+
- Maven 3.9+
- Optional for container deployment: Docker & Docker Compose

---

## Environment Variables

Set environment variables in your shell or deployment platform. Do not commit real secrets.

| Variable | Description | Default (`application.yml`) |
|---|---|---|
| `SERVER_PORT` | HTTP listening port | `8080` |
| `DEMO_TENANT_SECRET` | HMAC-SHA256 signing secret for `demo-tenant` | `local-demo-secret-change-me` |
| `DB_URL` | PostgreSQL JDBC URL (`postgres` profile) | `jdbc:postgresql://localhost:5432/supplier_webhook_db` |
| `DB_USERNAME` | PostgreSQL username (`postgres` profile) | `postgres` |
| `DB_PASSWORD` | PostgreSQL password (`postgres` profile) | *(required in `postgres` profile)* |
| `OAUTH2_TOKEN_URI` | OAuth2 token endpoint | `http://localhost:8080/mock/oauth/token` |
| `OAUTH2_CLIENT_ID` | OAuth2 Client Credentials ID | `demo-client` |
| `OAUTH2_CLIENT_SECRET` | OAuth2 Client Credentials secret | `demo-client-secret-change-me` |
| `OAUTH2_MOCK_ENABLED` | Enable simulated `/mock/oauth/token` | `true` (`false` in `postgres` profile) |
| `SUPPLIER_API_BASE_URL` | Supplier JSON API base URL | `http://localhost:8080/mock/suppliers` |
| `SUPPLIER_API_MOCK_ENABLED` | Enable simulated `/mock/suppliers/{id}` | `true` (`false` in `postgres` profile) |
| `LOGISTICS_API_BASE_URL` | Logistics XML API base URL | `http://localhost:8080/mock/logistics` |
| `LOGISTICS_API_MOCK_ENABLED` | Enable simulated `/mock/logistics/{id}` | `true` (`false` in `postgres` profile) |
| `ENRICHMENT_OVERALL_TIMEOUT_MS` | Overall timeout for parallel upstream calls | `4000` |
| `VENDOR_RATE_LIMIT_CAPACITY` | Outbound token bucket capacity per vendor | `10` |
| `VENDOR_RATE_LIMIT_REFILL_PER_SECOND` | Outbound token refill rate per vendor | `5` |

---

## Local Setup & Running the Application

### 1. Run with Local H2 + Simulated Upstream Endpoints
```powershell
mvn spring-boot:run
```
- Starts on `http://localhost:8080`.
- Uses in-memory H2 (`jdbc:h2:mem:supplierwebhook`).
- Health endpoint: `GET http://localhost:8080/actuator/health` -> `{"status":"UP"}`.

### 2. Run with PostgreSQL Profile
```powershell
$env:DB_URL="jdbc:postgresql://localhost:5432/supplier_webhook_db"
$env:DB_USERNAME="postgres"
$env:DB_PASSWORD="your-local-password"
$env:OAUTH2_TOKEN_URI="https://auth.example.com/oauth/token"
$env:OAUTH2_CLIENT_ID="your-client-id"
$env:OAUTH2_CLIENT_SECRET="your-client-secret"
$env:SUPPLIER_API_BASE_URL="https://suppliers.example.com/v1/suppliers"
$env:LOGISTICS_API_BASE_URL="https://logistics.example.com/v1/shipments"
mvn spring-boot:run "-Dspring-boot.run.profiles=postgres"
```

---

## API Endpoint Documentation

### Webhook Ingestion & Query
| Method | Path | Description |
|---|---|---|
| `POST` | `/api/v1/webhooks/{tenantId}` | Ingests raw JSON or XML webhook (`X-Event-Id`, `X-Signature`). Returns `202` (`ACCEPTED`), `200` (`DUPLICATE`), `401` (`INVALID_SIGNATURE`), `404` (`UNKNOWN_TENANT`), `429` (`RATE_LIMITED`). |
| `GET` | `/api/v1/webhooks/{tenantId}/events` | Lists all events for `{tenantId}` ordered newest first. |
| `GET` | `/api/v1/webhooks/{tenantId}/events/{eventId}` | Fetches a single tenant-scoped event (`404` if missing or owned by another tenant). |
| `GET` | `/api/v1/webhooks/{tenantId}/dead-letter` | Lists `DEAD_LETTER` events for `{tenantId}`. |
| `GET` | `/actuator/health` | Liveness/readiness check (`{"status":"UP"}`). |

### Example Webhook Request (PowerShell 5.1)

#### JSON payload triggering parallel Supplier + Logistics enrichment
```powershell
$body = '{"type":"order.synced","supplierId":"SUP-100","shipmentId":"SHP-100"}'
$secret = "local-demo-secret-change-me"
$hmac = [System.Security.Cryptography.HMACSHA256]::new([Text.Encoding]::UTF8.GetBytes($secret))
$hash = [Convert]::ToHexString($hmac.ComputeHash([Text.Encoding]::UTF8.GetBytes($body))).ToLower()

Invoke-RestMethod -Uri "http://localhost:8080/api/v1/webhooks/demo-tenant" -Method Post `
  -Headers @{"X-Event-Id"="evt-1001";"X-Signature"="sha256=$hash"} `
  -ContentType "application/json" -Body $body
```

#### Querying the enriched event after ~5 seconds
```powershell
Invoke-RestMethod -Uri "http://localhost:8080/api/v1/webhooks/demo-tenant/events/evt-1001" -Method Get
```

#### XML payload example
```powershell
$xmlBody = '<webhook><type>shipment.updated</type><shipmentId>SHP-200</shipmentId></webhook>'
$hmac = [System.Security.Cryptography.HMACSHA256]::new([Text.Encoding]::UTF8.GetBytes($secret))
$xmlHash = [Convert]::ToHexString($hmac.ComputeHash([Text.Encoding]::UTF8.GetBytes($xmlBody))).ToLower()

Invoke-RestMethod -Uri "http://localhost:8080/api/v1/webhooks/demo-tenant" -Method Post `
  -Headers @{"X-Event-Id"="evt-xml-200";"X-Signature"="sha256=$xmlHash"} `
  -ContentType "application/xml" -Body $xmlBody
```



---

## Behavior Details

### Simulated Upstream Endpoints (Local Development Only)
When `mock.enabled=true` (default in `application.yml`, disabled in `application-postgres.yml`), the following **simulated** endpoints run locally so the service can be demonstrated without external credentials:
- **OAuth2 (`POST /mock/oauth/token`)**: Validates `grant_type=client_credentials`, `client_id`, and `client_secret` and issues rotating simulated Bearer tokens (`sim-oauth-token-...`).
- **Supplier JSON (`GET /mock/suppliers/{supplierId}`)**: Requires `Authorization: Bearer ...`. Supports `SUP-100`, `SUP-200`, `SUP-DEMO`, plus `SUP-ERROR` (`503`) and `SUP-BAD-JSON` (malformed JSON). Unknown IDs return `404`.
- **Logistics XML (`GET /mock/logistics/{shipmentId}`)**: Requires `Authorization: Bearer ...`. Supports `SHP-100`, `SHP-200`, `SHP-DEMO`, plus `SHP-ERROR` (`503`) and `SHP-BAD-XML` (malformed XML). Unknown IDs return `404`.

> **Note:** These mock controllers are strictly local simulations and are not real external integrations.

### Parallel Enrichment & Partial Failures
- When a payload specifies both `supplierId` and `shipmentId`, `WebhookEnrichmentService` runs both HTTP calls concurrently on a bounded `ThreadPoolTaskExecutor` (`enrichment-` threads, default core `4`, max `8`, queue `50`) with an overall timeout (`4000ms`).
- If one upstream fails while the other succeeds, the successful result is still persisted (`enrichmentStatus = PARTIAL_FAILURE`), the event enters retry scheduling, and the next retry skips re-fetching the already-enriched side.

### Retry & Dead Letter Queue
- Initial status: `RECEIVED`.
- Failed processing attempts increment `attempts` and transition to `RETRY_SCHEDULED` with exponential delay `2^attempts` seconds (`2s` after failure 1, `4s` after failure 2).
- After `3` failed attempts (`maxAttempts = 3`), status transitions to `DEAD_LETTER` and `nextRetryAt` is cleared.
- Events stuck in `PROCESSING` longer than `staleProcessingTimeoutSeconds` (`120s`) are automatically reclaimed on subsequent polls.

### Rate Limiting
- Inbound tenant webhook protection remains a fixed-window limit of `10` validly signed, non-duplicate requests per `60` seconds per configured tenant.
- Outbound supplier and logistics calls each use a separate token bucket. Defaults are capacity `10` and refill `5` tokens/second; configure with `VENDOR_RATE_LIMIT_CAPACITY` and `VENDOR_RATE_LIMIT_REFILL_PER_SECOND`.
- Unknown tenants (`404`), invalid HMAC signatures (`401`), and already-persisted duplicate event IDs are rejected/acknowledged before consuming inbound quota.
- Upstream HTTP `429` is classified as `RATE_LIMITED`; a provided `Retry-After` value is included in the exception message. The existing event retry scheduler still uses its configured exponential backoff; it does not yet schedule directly from `Retry-After`.

---

## Running Tests

```powershell
mvn clean test
```

---

## Known Limitations

1. **Simulated Upstream APIs**: By default (`application.yml`), OAuth2, Supplier JSON, and Logistics XML point to local `/mock/*` endpoints because no real external partner credentials were provided.
2. **In-Memory OAuth2 Token Cache**: `OAuth2TokenService` caches tokens in JVM memory (`AtomicReference`); in a multi-instance deployment, each instance acquires and caches its own token.
3. **Coordination boundaries**: webhook duplicate prevention uses a database unique constraint and worker claiming uses database row locks; these coordinate instances sharing the same database, but there is no explicit Redis/distributed lock service. The outbound token bucket is currently JVM-local, so multiple service instances each have their own vendor quota bucket. Use a shared atomic store (for example Redis or a database-backed token bucket) before claiming a globally enforced vendor quota in a multi-instance deployment.
4. **H2 `ddl-auto: update`**: Convenient for local development and demo startups; for high-rigor production migrations, Flyway or Liquibase is recommended.

---

## Docker & Deployment

### Build and run with Docker
```powershell
docker build -t supplier-webhook-service .
docker run --rm -p 8080:8080 supplier-webhook-service
```
The default container profile uses the configured application defaults. For durable multi-instance deployment, configure the PostgreSQL profile and a managed PostgreSQL database.

### Cloud PaaS Deployment (Render / Railway / Fly.io)
1. Build using the included multi-stage `Dockerfile`.
2. Attach a managed PostgreSQL database and set `SPRING_PROFILES_ACTIVE=postgres`, `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `DEMO_TENANT_SECRET`, and real `OAUTH2_*` / `SUPPLIER_API_*` / `LOGISTICS_API_*` environment variables (with `*_MOCK_ENABLED=false`).
3. Configure the platform health check path to `/actuator/health`.
