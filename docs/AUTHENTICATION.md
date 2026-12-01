# Authentication

The backend supports verified email/password, verified phone OTP, and Google ID-token authentication. Every path issues the same platform JWT access token and opaque, server-side refresh session. Google ID tokens and phone verification tokens are never accepted as API bearer tokens.

## Endpoints

| Method | Path | Authentication | Purpose |
| --- | --- | --- | --- |
| `POST` | `/api/v1/auth/register/customers` | Public | Create a `CUSTOMER` account and session |
| `POST` | `/api/v1/auth/register/service-providers` | Public | Create a `SERVICE_PROVIDER` account and session |
| `POST` | `/api/v1/auth/phone/otp` | Public | Send a pre-authentication phone OTP |
| `POST` | `/api/v1/auth/phone/otp/verify` | Public | Verify an OTP and obtain a short-lived single-use verification token |
| `POST` | `/api/v1/auth/register/phone/customers` | Public, verified phone token in body | Create a phone-only `CUSTOMER` account and session |
| `POST` | `/api/v1/auth/register/phone/service-providers` | Public, verified phone token in body | Create a phone-only `SERVICE_PROVIDER` account and session |
| `POST` | `/api/v1/auth/login` | Public | Create a session using email and password |
| `POST` | `/api/v1/auth/login/phone` | Public, verified phone token in body | Create a session for an existing phone account |
| `POST` | `/api/v1/auth/email/verification/resend` | Public | Request another email code without disclosing account existence |
| `GET` | `/api/v1/auth/email/verify?token=...` | Public | Consume a previously issued legacy link |
| `POST` | `/api/v1/auth/email/verify` | Public | Verify `{ "email": "...", "code": "..." }` |
| `POST` | `/api/v1/auth/google` | Public | Verify a Google ID token, resolve/register an account, and create a platform session |
| `POST` | `/api/v1/auth/refresh` | Public, refresh token in body | Rotate a refresh session and issue new tokens |
| `POST` | `/api/v1/auth/logout` | Bearer JWT | Revoke the access token's current refresh session |
| `GET` | `/api/v1/me` | Bearer JWT | Return the authenticated account |
| `POST` | `/api/v1/me/auth-identities/google` | Bearer JWT | Explicitly link Google to the authenticated account |

There is no public administrator-registration endpoint and registration requests contain no role field. Unknown JSON properties cannot grant roles.

## Continue with Google

Web, Android, or iOS authenticates with Google client-side and sends the resulting **ID token** to `POST /api/v1/auth/google`. The backend verifies signature, issuer, expiry, configured audience and `email_verified`, then returns the normal `AuthResponse`. Clients must use the returned platform access token for subsequent API calls.

For a new identity, `requestedRole` must be `CUSTOMER` or `SERVICE_PROVIDER`; `ADMIN` is never allowed. Google-only accounts have no password hash, so password login fails with the same generic invalid-credentials response. Google email verification sets only `emailVerified`; it does not verify a phone or approve marketplace participation.

If the verified email already belongs to a native account, implicit merging is refused with `identity.google_account_link_required`. After native login, link explicitly through `/api/v1/me/auth-identities/google`. Linking requires the Google verified email to match the platform email and cannot change roles.

## Register

Customer:

```http
POST /api/v1/auth/register/customers
Content-Type: application/json

{
  "email": "customer@example.test",
  "password": "replace-with-a-strong-password"
}
```

Customer registration collects email and password. Provider registration at `/api/v1/auth/register/service-providers` also accepts an optional E.164 phone. A customer may add a phone through the profile endpoint and verify it through contact verification. New passwords require at least 8 characters and must fit within 72 UTF-8 bytes. The backend blocks common, numeric-only, and repeated-character passwords and returns `identity.password_policy` with a user-facing explanation. Apply this same rule to registration, reset, and settings. Existing passwords continue to work for sign-in.

Successful registration returns HTTP `201`:

```json
{
  "tokenType": "Bearer",
  "accessToken": "<jwt>",
  "accessTokenExpiresAt": "2026-11-10T18:00:00Z",
  "refreshToken": "<opaque-one-time-token>",
  "refreshTokenExpiresAt": "2026-12-10T17:45:00Z",
  "user": {
    "id": "00000000-0000-0000-0000-000000000001",
    "email": "customer@example.test",
    "status": "ACTIVE",
    "roles": ["CUSTOMER"]
  }
}
```

Passwords are BCrypt-hashed. Refresh tokens are never stored directly; PostgreSQL stores a SHA-256 fingerprint.

Creating an email/password account does **not** mark its email verified. Registration requests delivery of a six-digit verification code after the account commits. The registration response contains a session so the user can continue the allowed onboarding steps, but a later password login returns `identity.email_not_verified` until verification succeeds. Accounts that existed before this migration retain their previous password-login behavior; they are not falsely marked verified.

## Email verification

Brevo's HTTPS transactional API delivers codes. A code expires after five minutes and can be used once. Only its keyed hash is stored, bound to the account and current email. Five incorrect submissions lock the challenge. A replacement invalidates the prior challenge. Changing an email clears its verified flag and requests a code subject to the issuance limits.

```http
POST /api/v1/auth/email/verification/resend
Content-Type: application/json

{ "email": "customer@example.test" }
```

The resend endpoint returns an empty `202` for eligible, unknown, verified and throttled addresses. This acknowledges the request for processing. Delivery can fail independently. A 60-second cooldown and a limit of five issuances per hour apply per account and address. An overloaded resend queue can return `429` regardless of address.

```http
POST /api/v1/auth/email/verify
Content-Type: application/json

{ "email": "customer@example.test", "code": "<six digits>" }
```

A successful submission persists email verification and returns the email and phone verification flags. Invalid, expired, used, and locked codes return the same error as an unknown address. Legacy verification links and `{ "token": "..." }` requests remain accepted until those links expire.

## Phone registration and login

Phone registration and phone login use the same three-step pre-authentication flow:

1. `POST /api/v1/auth/phone/otp` with `{ "phone": "+251911234567" }`; save the returned `challengeId`.
2. `POST /api/v1/auth/phone/otp/verify` with `{ "challengeId": "...", "code": "123456" }`; save the returned `verificationToken`.
3. Consume that token exactly once at one of the phone registration endpoints or `/api/v1/auth/login/phone` using `{ "verificationToken": "..." }`.

The OTP expires after five minutes; the verification token expires after ten minutes. Both are single-use. OTP hashes are bound to the exact phone/challenge, attempts are capped at five, and resend plus hourly account/phone/client limits are enforced. A Tera queue-success response means only that submission was accepted—not delivery and not verification. Phone-only accounts store `email=null`, `phoneVerified=true`, and no password hash. They can later add identity-owned email through the supported profile flow, but cannot use password login without a password credential.

## Login and access tokens

```http
POST /api/v1/auth/login
Content-Type: application/json

{
  "email": "customer@example.test",
  "password": "replace-with-a-strong-password"
}
```

Use the returned access token on protected requests:

```http
Authorization: Bearer <access-token>
```

Access tokens contain account ID, roles, session ID, issuer, expiration, account status and credential version. Protected requests re-read current account state; suspended, deactivated, deleted, or credential-version-invalid accounts are rejected even if a JWT has not expired.

### Delete the current account

After the user confirms deletion, send `DELETE /api/v1/me` with their bearer access token. The endpoint takes no account ID or body and returns `204`. On success, clear saved tokens and sign out. Active customer and service provider accounts can use the endpoint. Administrator accounts cannot use self-service deletion.

Deletion removes the original account, credentials, sessions, linked identities, profiles, and private verification data. Shared bookings, payment records and conversations retain an anonymous participant. Conversations close and text authored by the deleted account in shared messages, requests and proposals is removed. Protected files become inaccessible immediately and storage deletion is retried in the background.

## `/me`

`GET /api/v1/me` derives identity only from the validated JWT subject. The client cannot supply a user ID. The response includes account/contact-verification and marketplace-verification state but never password hashes, refresh-token hashes, or refresh-token secrets.

## Refresh rotation

```http
POST /api/v1/auth/refresh
Content-Type: application/json

{ "refreshToken": "<current-refresh-token>" }
```

Refresh is one-time rotation. A successful call revokes the supplied session and returns a new access token and refresh token. Reusing the old token returns `identity.invalid_refresh_token`. Expired, revoked, malformed, credential-version-mismatched, or inactive-account sessions are also rejected.

## Logout

```http
POST /api/v1/auth/logout
Authorization: Bearer <access-token>
```

Logout returns HTTP `204` and revokes the refresh session identified by the JWT `sid` claim. The revoked refresh token cannot be used again. The already-issued access JWT remains structurally valid until expiry unless account state or credential version invalidates it.

## Account status and roles

Account statuses are `ACTIVE`, `SUSPENDED`, and `DEACTIVATED`. Only `ACTIVE` accounts may log in, refresh, or use authenticated endpoints.

Roles are `CUSTOMER`, `SERVICE_PROVIDER`, and `ADMIN`. Controllers enforce role boundaries with method security. Administrator accounts are provisioned operationally, never through public registration.

Authentication/contact ownership and marketplace verification are different concepts. A valid login does not mean a customer/provider is marketplace approved.

## Common errors

All errors use `application/problem+json` and include a stable `code` and correlation `requestId` when available.

| Status | Code | Meaning |
| --- | --- | --- |
| `400` | `request.validation_failed` | Registration/login fields fail validation |
| `400` | `request.invalid_body` | JSON is missing or malformed |
| `401` | `identity.invalid_credentials` | Email/password is incorrect or unknown |
| `401` | `identity.email_not_verified` | A newly registered native account has not completed email verification |
| `401` | `identity.account_inactive` | Account is suspended or deactivated |
| `401` | `identity.invalid_refresh_token` | Refresh session is invalid, expired, reused, or revoked |
| `401` | `security.authentication_required` | JWT is absent, invalid, expired, or account state is no longer valid |
| `403` | `security.access_denied` | JWT is valid but its role cannot perform the operation |
| `409` | `identity.contact_already_registered` | Email or phone is already registered |
| `409` | `identity.email_verification_used` | Email token was already consumed |
| `409` | `identity.phone_auth_token_used` | Phone verification token was already consumed |
| `410` | `identity.email_verification_expired` | Email token expired |
| `410` | `identity.phone_otp_expired` / `identity.phone_auth_token_expired` | OTP or verification token expired |
| `429` | `identity.email_verification_cooldown` / `identity.email_verification_rate_limit` | Email resend limit reached |
| `429` | `identity.phone_otp_cooldown` / `identity.phone_otp_rate_limit` | Phone OTP limit reached |

## Required secrets

`JWT_SECRET_BASE64` must be supplied at runtime and decode to at least 32 random bytes. Generate a local value in PowerShell:

```powershell
$bytes = New-Object byte[] 48
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
$rng.GetBytes($bytes)
$rng.Dispose()
$env:JWT_SECRET_BASE64 = [Convert]::ToBase64String($bytes)
```

Never commit JWT keys, passwords, access tokens, refresh tokens, or payment webhook secrets.

`GOOGLE_ALLOWED_CLIENT_IDS` is an optional comma-separated allowlist for web, Android and iOS OAuth client IDs. When blank, native authentication remains available and the Google endpoint returns `identity.google_auth_unavailable`.

For local email delivery, set `BREVO_API_KEY`, `BREVO_FROM_EMAIL` (a sender verified in Brevo) and optionally `BREVO_FROM_NAME` (defaults to `Lenny`) in the backend process environment. Run against an isolated development database, register an address you control, read the code in the inbox, and submit it to the verification endpoint. Confirm password login succeeds after verification. Phone OTP delivery uses the adapter selected by `SMS_PROVIDER`: `tera` requires `TERA_SMS_API_KEY` and `TERA_SMS_DEVICE_ID`, while `smsethiopia` requires `SMSETHIOPIA_API_KEY`. Keep provider credentials in the backend environment.
