# Skilled Services Booking Platform — Backend

Deployable Kotlin/Spring Boot backend for an Addis Ababa home-services marketplace. One modular-monolith REST API and one PostgreSQL database serve web, mobile, and future admin clients.

This branch completes Milestones 1–8 plus verified email/password, phone OTP, and Google platform sessions; profiles and verification; provider discovery; service requests and invitations; Posting Fee publication; proposals; transactional Booking lifecycle; communication/support; reciprocal feedback; administrator reporting; and advisory AI category suggestions.

## Stack and architecture

- Kotlin, Java 21 toolchain, Spring Boot 4.1.2, MVC, Security and Data JPA
- PostgreSQL 17, Flyway V1–V15, Testcontainers
- JWT access tokens plus opaque server-side refresh sessions
- OpenAPI/Swagger, RFC 9457 ProblemDetail responses and correlation IDs
- Modular-monolith packages with domain/application/API/infrastructure boundaries
- Protected-object storage abstraction for profile photos, verification evidence, and request attachments

Flyway owns schema evolution; Hibernate validates it. Clients never connect directly to PostgreSQL. See [architecture](docs/architecture.md) and the [team handoff](docs/TEAM_HANDOFF.md).

## Prerequisites

- Docker Desktop (Linux containers)
- Git
- PowerShell on Windows, or Bash on Linux/macOS
- JDK 21 only when running outside Docker

## Quick start

For the complete containerized backend and PostgreSQL stack:

```powershell
.\scripts\docker-local.ps1
```

```bash
./scripts/docker-local.sh
```

The scripts update from `main`, generate private local secrets, rebuild the image, run Flyway, and wait for the API at `http://localhost:8082`. See [Docker setup for mobile developers](docs/DOCKER_LOCAL.md) for emulator, simulator, and physical-device URLs.

To run the API directly on the host, set `MESSAGE_ENCRYPTION_KEY_BASE64` in your environment to a persistent Base64-encoded 32-byte key. You can generate it with `openssl rand -base64 32`. Keep the same key across restarts of this database.

```powershell
Copy-Item .env.example .env
docker compose up -d postgres

$bytes = New-Object byte[] 48
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
$rng.GetBytes($bytes)
$rng.Dispose()
$env:JWT_SECRET_BASE64 = [Convert]::ToBase64String($bytes)

.\gradlew.bat bootRun
```

Open Swagger UI at `http://localhost:8080/swagger-ui.html`, OpenAPI JSON at `http://localhost:8080/v3/api-docs`, and health at `http://localhost:8080/actuator/health`. No permanent admin password is bundled; the explicitly enabled local bootstrap is documented in [local development](docs/LOCAL_DEVELOPMENT.md).

## Verify

Docker must be running because integration tests use real PostgreSQL rather than H2.

```powershell
.\gradlew.bat clean test --no-daemon --console=plain
.\gradlew.bat clean test bootJar --rerun-tasks --no-daemon --console=plain
.\scripts\smoke-test.ps1
```

## Developer references

- [Authentication and session model](docs/AUTHENTICATION.md)
- [Complete API reference](docs/API_REFERENCE.md)
- [Fresh-clone local development](docs/LOCAL_DEVELOPMENT.md)
- [Docker setup for mobile developers](docs/DOCKER_LOCAL.md)
- [Architecture and contributor handoff](docs/TEAM_HANDOFF.md)
- [Executed Milestones 1–4 test report](docs/TEST_REPORT_MILESTONES_1_TO_4.md)
- [Executed Milestones 4.5–6 test report](docs/TEST_REPORT_MILESTONES_4_5_TO_6.md)
- [Executed Milestone 7 test report](docs/TEST_REPORT_MILESTONE_7.md)
- [Executed Milestone 8 test report](docs/TEST_REPORT_MILESTONE_8.md)
- [Final backend test report](docs/FINAL_BACKEND_TEST_REPORT.md)
- [Frontend integration contract](docs/frontend-integration.md)
- [Generated OpenAPI contract](docs/openapi.json)
- [Swagger endpoint guide](docs/SWAGGER_ENDPOINTS.md)
- [Render + Supabase staging deployment](docs/DEPLOYMENT_RENDER_SUPABASE.md)
- [Postman collection and local environment](docs/postman/SkilledServices.postman_collection.json)

The Spring AI feature is disabled by default. Set `SPRING_AI_CHAT_MODEL=openai`, `OPENAI_API_KEY`, and optionally `OPENAI_CHAT_MODEL` to enable advisory suggestions; customers always make the authoritative category selection. The backend does not implement provider service payments, escrow, wallets, payouts, automatic final pricing, government/background checking, or autonomous AI decisions.

## Server deployment

See [the deployment guide](deploy/README.md) for the manual GitHub Actions deployment to Docker Compose.

- [Admin account directory](docs/ADMIN_ACCOUNTS.md)
