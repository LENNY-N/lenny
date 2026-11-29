# Render + Supabase staging deployment

This guide prepares a shared staging deployment. It does not replace the platform's native/Google authentication, first-party JWTs, refresh sessions, Spring Data/JPA, or Flyway. Clients call only the Spring Boot API; they do not access the Supabase database or private bucket directly.

## Architecture

```text
Web / Mobile --HTTPS--> Render Web Service (Spring Boot/Kotlin)
                              |                 |
                              v                 v
                    Supabase PostgreSQL   Supabase private Storage
                    Session pooler/JDBC   S3-compatible endpoint
```

Current `main` contains Flyway migrations V1–V12. Flyway applies them in order and Hibernate then validates the schema.

## 1. Supabase project

1. Create a Supabase project in the desired staging region.
2. Do not use Supabase Auth. Do not place Supabase client libraries or database credentials in frontend/mobile clients.
3. Disable the Data API for this project (or expose no application schemas). The backend uses PostgreSQL JDBC only.
4. In **Connect**, choose **Shared Pooler → Session mode**. This is the IPv4-compatible option for a persistent Render backend and normally uses port `5432`. Copy the host and pooled username exactly; do not derive them from the region.
5. Enforce SSL in Supabase database settings.
6. Build the JDBC URL without embedding credentials:

   ```text
   jdbc:postgresql://<session-pooler-host>:5432/postgres
   ```

   Supply the pooled username separately as `DB_USERNAME` and the database password separately as `DB_PASSWORD`. This prevents reserved password characters from corrupting a URL. The staging profile passes `sslmode=require` through `DB_SSL_MODE`.

7. Create a **private** file bucket named `lenny-protected`. Do not make it public.
8. In **Storage → Configuration → S3**, enable the S3 protocol and generate server credentials. Record the endpoint, region, access key ID, and secret once. S3 access keys bypass Storage RLS and therefore remain backend-only secrets.
9. Use the direct storage endpoint shown by Supabase, normally:

   ```text
   https://<project-ref>.storage.supabase.co/storage/v1/s3
   ```

The application uses AWS Signature V4, endpoint override, and path-style requests as required by Supabase. It never returns S3 credentials, internal object keys, permanent public URLs, or presigned URLs.

Official references: [Supabase database connections](https://supabase.com/docs/guides/database/connecting-to-postgres), [Supabase S3 authentication](https://supabase.com/docs/guides/storage/s3/authentication), and [Supabase S3 compatibility](https://supabase.com/docs/guides/storage/s3/compatibility).

## 2. Render Web Service

Recommended exact settings:

| Setting | Value |
| --- | --- |
| Service type | Web Service |
| Repository | `https://github.com/yonathanalulam/lenny` |
| Branch | `main` after the deployment-preparation work is reviewed and merged |
| Runtime | Docker |
| Dockerfile | `./Dockerfile` |
| Plan | Free (`512 MiB`, one instance) |
| Health-check path | `/actuator/health` |
| Auto-deploy | Team choice; disable for controlled staging releases |

Render provides `PORT`; Spring binds to `${PORT:10000}` on `${SERVER_ADDRESS:0.0.0.0}`. The Docker image uses the same fallback and still honors Render's runtime value. The included `render.yaml` contains only non-secret defaults and prompts for deployment-specific values.

Render Free has an ephemeral filesystem and may spin down. All durable protected uploads must therefore use `PROTECTED_STORAGE_BACKEND=supabase-s3`. Do not use `local` on shared staging.

Recommended memory setting for the 512 MiB Free instance:

```text
JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=60 -XX:InitialRAMPercentage=20 -XX:+ExitOnOutOfMemoryError
```

The image uses Java 21, runs as a non-root user, logs to stdout/stderr, and contains no build-time secrets.

Official references: [Render web-service port binding](https://render.com/docs/web-services), [health checks](https://render.com/docs/health-checks), and [Free service filesystem behavior](https://render.com/docs/free).

## 3. Render environment variables

Enter these in Render. Values marked **secret** are backend-only and must not be copied to client apps, logs, source control, or build arguments.

Only the deployed API base URL and Google OAuth client IDs are frontend-safe. Database details, storage details, and all secrets remain backend-only even when a value (such as a host or region) is not itself a credential.

| Variable | Required | Classification | Value/meaning |
| --- | --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | Yes | Non-secret | `staging` |
| `DB_URL` | Yes | Backend-only | JDBC URL for Supabase Shared Pooler Session mode |
| `DB_USERNAME` | Yes | Backend-only | Pooled username from Supabase Connect |
| `DB_PASSWORD` | Yes | **Secret** | Supabase database password |
| `DB_SSL_MODE` | Yes | Non-secret | `require` |
| `DB_MAX_POOL_SIZE` | Recommended | Non-secret | `5` |
| `DB_MIN_IDLE` | Recommended | Non-secret | `1` |
| `JWT_SECRET_BASE64` | Yes | **Secret** | At least 32 random bytes, Base64-encoded |
| `CORS_ALLOWED_ORIGINS` | Yes | Non-secret | Comma-separated exact origins; no `*` |
| `PROTECTED_STORAGE_BACKEND` | Yes | Non-secret | `supabase-s3` |
| `SUPABASE_S3_ENDPOINT` | Yes | Backend-only | Direct HTTPS S3 endpoint from Storage settings |
| `SUPABASE_S3_REGION` | Yes | Backend-only | Region shown in Storage S3 settings |
| `SUPABASE_S3_ACCESS_KEY` | Yes | **Secret** | Server S3 access key ID |
| `SUPABASE_S3_SECRET_KEY` | Yes | **Secret** | Server S3 secret access key |
| `SUPABASE_STORAGE_BUCKET` | Yes | Backend-only | `lenny-protected` |
| `GOOGLE_ALLOWED_CLIENT_IDS` | Optional | Backend config | Comma-separated web/Android/iOS OAuth client IDs |
| `SMTP_HOST` | Email verification | Non-secret | `smtp.resend.com` |
| `SMTP_PORT` | Email verification | Non-secret | `2587`; Resend STARTTLS port not blocked by Render Free |
| `SMTP_USERNAME` | Email verification | Non-secret | `resend` |
| `SMTP_PASSWORD` | Email verification | **Secret** | Resend API key used as the SMTP password |
| `SMTP_AUTH` | Email verification | Non-secret | Usually `true` |
| `SMTP_STARTTLS` | Email verification | Non-secret | Usually `true` |
| `EMAIL_FROM` | Email verification | Backend config | Verified sender address |
| `EMAIL_VERIFICATION_URL` | Email verification | Non-secret | Public backend URL ending in `/api/v1/auth/email/verify` |
| `SMS_PROVIDER` | Phone OTP | Non-secret | `tera` or `smsethiopia`; defaults to `tera` |
| `TERA_SMS_API_KEY` | Tera only | **Secret** | Rotated Tera gateway API key; never expose to a client or log |
| `TERA_SMS_DEVICE_ID` | Tera only | Backend-only | Tera device ID authorized by the rotated key |
| `SMSETHIOPIA_API_KEY` | SMSEthiopia only | **Secret** | Server API key sent only in the provider `KEY` header |
| `SPRING_AI_CHAT_MODEL` | Yes | Non-secret | `none` unless AI is deliberately enabled |
| `OPENAI_API_KEY` | AI only | **Secret** | Required only when chat model is `openai` |
| `OPENAI_CHAT_MODEL` | AI only | Non-secret | Model identifier, for example `gpt-5-mini` |
| `POSTING_FEE_PROVIDER` | Yes | Non-secret | `unavailable` in staging |
| `DEV_ADMIN_ENABLED` | Optional | Non-secret | `false` by default |
| `DEV_ADMIN_EMAIL` | Bootstrap only | Backend config | Unique staging administrator email |
| `DEV_ADMIN_PASSWORD` | Bootstrap only | **Secret** | Unique 12–128 character password |
| `JAVA_TOOL_OPTIONS` | Recommended | Non-secret | Memory flags shown above |

`PORT` is supplied by Render. Optional Hikari timeout variables are documented in `.env.example`; the staging defaults are conservative for one small shared instance.

### CORS

`CORS_ALLOWED_ORIGINS` is a comma-separated list of exact origins, with scheme and port where applicable:

```text
https://staging-frontend.example.test,http://localhost:5173
```

Do not use `*`; credentialed wildcard CORS is rejected during startup.

### Google authentication

Supply every OAuth client ID whose Google ID tokens may be exchanged: web, Android, and/or iOS. Google remains an identity source only; successful exchange returns platform JWT and refresh tokens. With no allowlist, native authentication starts normally and Google authentication fails closed.

### SMS phone OTP

Set `SMS_PROVIDER` to `tera` or `smsethiopia`. For Tera, set `TERA_SMS_API_KEY` and `TERA_SMS_DEVICE_ID`; its base URL defaults to `https://sms.tera.et` and must not be overridden in staging/production. For SMSEthiopia, set only `SMSETHIOPIA_API_KEY`; the adapter always uses `https://smsethiopia.com/api/sms/send` and normalizes accepted Ethiopian numbers to `2519XXXXXXXX`. Missing selected-provider credentials fail only OTP submission and do not prevent normal application startup. The backend sends one recipient per request and never returns or logs the code.

To perform one controlled real-SMS check after deployment:

1. Rotate the selected provider key, configure `SMS_PROVIDER` and that provider's required variables, and redeploy.
2. Use a dedicated test account and a controlled Ethiopian E.164 number; save that phone through its authenticated profile.
3. Request one OTP, copy `challengeId`, and obtain the code only from the controlled handset.
4. Verify once and confirm `/api/v1/me` reports `phoneVerified=true`; retry the same challenge and confirm a conflict.
5. Inspect logs for request IDs/status only—never the API key, message body, phone, or OTP—then rotate/remove test credentials if they were temporary.

Automated tests mock both external gateways and never contact either SMS provider.

### SMTP email verification

Use Resend at `smtp.resend.com:2587` with username `resend`, the Resend API key as `SMTP_PASSWORD`, authentication enabled, and STARTTLS enabled. Render Free blocks outbound SMTP ports 25, 465, and 587, so staging must not use those ports.

Set `EMAIL_VERIFICATION_URL` to the base deployed backend GET endpoint without a query string, for example `https://<service>.onrender.com/api/v1/auth/email/verify`. The service appends the URL-encoded `?token=...` parameter. Clicking the resulting link invokes the public GET endpoint, validates and consumes the token, persists `emailVerified=true`, and returns the contact-verification JSON response. Registration commits independently of the external delivery call; a transient SMTP failure is logged only by challenge ID and the user may use the rate-limited resend endpoint. The backend never logs or returns raw email-verification tokens. Confirm the `EMAIL_FROM` sender/domain in Resend before production launch.

### Spring AI

AI is optional. `SPRING_AI_CHAT_MODEL=none` requires no API key and the application starts without a `ChatModel`. If deliberately set to `openai`, supply `OPENAI_API_KEY`. The category suggestion remains advisory.

### Posting Fee

Staging forces the provider to `unavailable`. The signed `local-test` adapter cannot load in `staging` or `prod`.

> This is a test payment flow, not real payment processing. No real provider is configured and no real card/payment data should be entered.

Publication-payment testing that relies on `local-test` remains local until a real provider is selected.

### Optional staging administrator

The existing bootstrap is opt-in, BCrypt-hashes the supplied password, creates the account only when absent, refuses an email owned by a non-admin, and logs no credentials. To use it once, set all three `DEV_ADMIN_*` values, deploy, confirm the admin exists, then set `DEV_ADMIN_ENABLED=false` and redeploy. It remains impossible in `prod`. There is no public admin registration.

## 4. First startup and migration verification

On the first startup against an empty database:

1. Flyway creates `flyway_schema_history` and applies V1 through V14.
2. Hibernate starts only if schema validation succeeds.
3. Render marks the service healthy only when `/actuator/health` returns `UP`.

Use a read-only SQL query in Supabase to verify migration state:

```sql
SELECT installed_rank, version, description, success
FROM flyway_schema_history
ORDER BY installed_rank;
```

Confirm the latest version is `14`, every row has `success=true`, startup logs contain no Flyway/Hibernate validation error, and the health endpoint is `UP`. Do not manually recreate or edit migration-managed tables.

## 5. Staging smoke test

After deployment, run from a trusted workstation:

```powershell
.\scripts\staging-smoke-test.ps1 -BaseUrl "https://<service>.onrender.com"
```

It checks health, disposable native customer registration, `/me`, login, refresh rotation, logout, and revoked-refresh rejection. It exits nonzero on failure and performs no admin or payment operation.

## 6. Supabase protected-storage smoke test

Use generated disposable content, never real identity documents.

1. Register disposable customers A and B.
2. Create two small valid JPEG or PNG fixtures that contain no personal information.
3. As A, submit the fixtures as the passport front and selfie using the [customer multipart example](API_REFERENCE.md#verification-and-protected-evidence).
4. Confirm the response exposes an API `downloadPath`, not a bucket URL, storage key, endpoint, or credential.
5. In the private `lenny-protected` bucket, confirm an opaque `verification/<uuid>/<uuid>` object exists for each file.
6. Read-only database verification:

   ```sql
   SELECT id, storage_key, created_by, created_at
   FROM protected_objects
   ORDER BY created_at DESC
   LIMIT 5;
   ```

7. Download through the returned API path using A's bearer token and compare the bytes.
8. Request the same API path using B's token and confirm `403`.
9. Confirm no response or log contains S3 credentials or a permanent public URL.

The API remains the authorization boundary. The bucket must remain private; no presigned URL flow is introduced.

## 7. Security checklist

- No Supabase database, S3, JWT, Google, AI, webhook, or admin secret is committed.
- No client connects directly to PostgreSQL or receives server S3 credentials.
- Protected files are durable in Supabase, not Render's filesystem.
- Only `/actuator/health` and `info` are exposed by management configuration; environment, beans, config props, and heap dumps are not exposed.
- Public errors retain ProblemDetail without stack traces.
- CORS uses exact configured origins.
- Production and staging cannot activate the local-test payment adapter.
- Flyway remains authoritative and historical migrations are unchanged.

This preparation does not prove hosted operation. A real Render/Supabase deployment and the smoke checks above are still required.
