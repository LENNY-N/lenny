# API reference — Milestones 1–8

This is the human-readable companion to [`openapi.json`](openapi.json). The generated OpenAPI document and controller code remain the schema-level authority. All paths are relative to the API host (locally `http://localhost:8080`).

Protected calls use `Authorization: Bearer <access-token>`. `C` means `CUSTOMER`, `P` means `SERVICE_PROVIDER`, and `A` means `ADMIN`. Successful JSON field names and enums are defined in OpenAPI; the fields below identify the important inputs and outputs rather than duplicating every schema constraint.

## Common behavior

- Errors use `application/problem+json` with `status`, `title`, `detail`, `instance`, stable `code`, and `requestId` where available.
- Typical security errors are `security.authentication_required` (401) and `security.access_denied` (403).
- Pagination uses zero-based `page` and bounded `size`; page responses contain `content`, `page`, `size`, `totalElements`, and `totalPages`.
- IDs are UUIDs. Dates/times use ISO-8601 representations from OpenAPI.
- Authentication does not imply marketplace eligibility. Request, job, invitation, and proposal actions also enforce ownership, verification, profile, category, and state rules.

## System and identity

| Method and path | Auth | Purpose and principal fields | Important state/errors |
| --- | --- | --- | --- |
| `GET /api/v1/health` | Public | Process liveness; returns `status`, `service`, `timestamp`. | Does not prove dependency readiness. Actuator also exposes `/actuator/health`. |
| `GET /api/v1/districts` | Public | Return the 11 canonical Addis Ababa district-level service areas as `{id, name, city}`. | New area selections use these IDs; the narrow legacy behavior for existing clients and profiles is documented under profile PUT. |
| `POST /api/v1/auth/register/customers` | Public | Register native account from `email` and `password`; returns access/refresh tokens and `user`. | Assigns only `CUSTOMER`; 400 validation, 409 `identity.contact_already_registered`. |
| `POST /api/v1/auth/register/service-providers` | Public | Register from `email`, optional E.164 `phone`, and `password`; returns session. | Assigns only `SERVICE_PROVIDER`; 400 validation, 409 duplicate contact. |
| `POST /api/v1/auth/phone/otp` | Public | Send a six-digit pre-authentication OTP to `{phone}` and return challenge/expiry/cooldown metadata. | Five-minute expiry; no account-existence disclosure; 429 cooldown/rate limit, 502 gateway failure. |
| `POST /api/v1/auth/phone/otp/verify` | Public | Verify `{challengeId, code}` and return a ten-minute `verificationToken`. | Five attempts; OTP and resulting token are single-use and bound to the phone. |
| `POST /api/v1/auth/register/phone/customers` | Public verified-phone token | Consume `{verificationToken}` to create a phone-only customer and token pair. | Email/password remain absent; phone is verified; duplicate phone returns 409. |
| `POST /api/v1/auth/register/phone/service-providers` | Public verified-phone token | Consume `{verificationToken}` to create a phone-only provider and token pair. | Marketplace verification remains independently `PENDING`. |
| `POST /api/v1/auth/login` | Public | `email`, `password`; returns token pair and account. | New native accounts must verify email; 401 invalid credentials, inactive account, or `identity.email_not_verified`. |
| `POST /api/v1/auth/password/forgot` | Public | Request a recovery code with either `{"email":"user@example.com"}` or `{"phone":"+251911234567"}`. | Empty 202 acknowledges processing regardless of account state. |
| `POST /api/v1/auth/password/reset` | Public | Send the same `email` or `phone`, plus `code` and `newPassword`. | 204 on success. Invalid, expired, used, and exhausted codes return 400 `identity.password_otp_invalid`. |
| `POST /api/v1/me/password/otp` | Signed in | Request a settings code with `{"channel":"EMAIL"}` or `{"channel":"PHONE"}`. | Empty 202. Delivery uses the account's verified contact for that channel. |
| `POST /api/v1/me/password/change` | Signed in | Send `channel`, `code`, and `newPassword` from settings. | 204 on success. Sign in again after reset or change. |
| `POST /api/v1/auth/login/phone` | Public verified-phone token | Consume `{verificationToken}` to log in an existing phone account. | Unknown phone is a generic invalid-credentials response; token cannot be replayed. |
| `POST /api/v1/auth/email/verification/resend` | Public | Request another OTP for `{email}`. | Empty 202 acknowledges processing. Cooldown and hourly limits apply without disclosing account state. |
| `GET /api/v1/auth/email/verify?token=...` | Public | Consume an existing legacy verification-link token. | Returns contact flags. New challenges use codes. |
| `POST /api/v1/auth/email/verify` | Public | Verify `{email, code}`. Also accepts existing legacy tokens as `{token}`. | Returns contact flags on success. Codes expire after five minutes and lock after five incorrect attempts. |
| `POST /api/v1/auth/google` | Public | Google `idToken`, optional first-registration `requestedRole` and `phone`; returns the platform token pair. | Validates Google issuer/signature/expiry/audience/email; existing-email collision requires explicit linking. |
| `POST /api/v1/auth/refresh` | Refresh token | `refreshToken`; atomically rotates session and returns a new token pair. | Token is one-use; 401 `identity.invalid_refresh_token` for expired/revoked/reused tokens. |
| `POST /api/v1/auth/logout` | Bearer, any role | Revokes the refresh session identified by the JWT; no body, 204 response. | A revoked refresh token cannot rotate again. |
| `GET /api/v1/me` | Bearer, any role | Returns authenticated account identity, contact verification, roles and marketplace-verification state. | Subject always comes from JWT; never returns password/token hashes. |
| `POST /api/v1/me/marketplace-mode` | Bearer, registered provider in either mode | Send `{"mode":"CUSTOMER"}` or `{"mode":"SERVICE_PROVIDER"}`. | 200 with the usual auth response and a replacement access and refresh token. 403 for accounts registered as customers. |
| `DELETE /api/v1/me` | Bearer, customer or provider | Permanently delete the signed-in account. | 204. Invalidates sessions, removes private data and credentials, and retains shared history under an anonymous participant. Protected file removal is queued. |
| `POST /api/v1/me/auth-identities/google` | Bearer, any role | Link a verified matching-email Google identity to the current account. | 400 email mismatch; 409 identity already linked. |
| `POST /api/v1/me/contact-verification/phone/otp` | Bearer, any role | Submit one six-digit OTP to the account's current E.164 phone; returns challenge/expiry/cooldown metadata only. | 202 means gateway queue acceptance only; 429 cooldown/rate limit; 502 gateway failure. |
| `POST /api/v1/me/contact-verification/phone/otp/verify` | Bearer, any role | Verify `{challengeId, code}` for the owning account/current phone. | Five-minute expiry, five attempts, one-time use; only success sets `phoneVerified=true`. |

Changing marketplace mode invalidates earlier tokens for the account. Replace both stored tokens using the switch response. The mode persists across login and refresh. `user.roles` contains the active role, `user.marketplaceMode` identifies the selected mode, and `user.canSwitchMarketplaceMode` identifies eligible provider accounts.

The first customer switch copies the provider's name and photo. A known district is copied when available, and customer onboarding collects it otherwise. An approved provider can reuse that approval unless they have submitted their own customer verification for review. Customer profile changes apply to that profile, and shared contact details are read-only in customer mode for these accounts. Send the customer bearer token on provider discovery requests so the backend can exclude the account's own provider profile.

Password codes are for active accounts with an existing Lenny password and a verified delivery contact.
Reset and settings codes are separate. Each code expires in five minutes, allows five attempts and
can be used once. The backend issues up to five codes per hour per account and purpose, with a
60-second cooldown. During the cooldown, the existing code remains usable until it expires.

See [`AUTHENTICATION.md`](AUTHENTICATION.md) for examples and the full session model. Email creation is not verification, Tera queue acceptance is not phone verification, and Google is only an identity provider; the platform session remains authoritative.

## Communication, notifications, moderation, and preferences

| Method and path | Auth | Purpose and important behavior |
| --- | --- | --- |
| `POST /api/v1/me/conversations` | Any authenticated participant | Open/idempotently return a relationship-backed conversation using exactly one `requestId`, `proposalId`, or `bookingId`; Job Posting customers also provide `counterpartAccountId` before provider selection. |
| `GET /api/v1/me/conversations` | Participant | Deterministic paginated participant conversations, including blocked and closed threads. |
| `GET /api/v1/me/conversations/{id}` | Participant | Conversation metadata with `isBlocked` (true when either participant has blocked the other). |
| `POST /api/v1/me/conversations/{id}/close` | Participant | Set the conversation to `CLOSED` and return its metadata. Repeating the request returns the same state. |
| `GET /api/v1/me/conversations/{id}/messages` | Participant | Database-paginated newest-first message history. |
| `POST /api/v1/me/conversations/{id}/messages` | Participant | Send `{ body, clientMessageId? }` with a 1–4000 character body and optional UUID for safe retries. |
| `POST /api/v1/me/conversations/{id}/read` | Participant | Mark only received unread messages read. |

| `GET /api/v1/me/notifications` | Recipient | Page notifications; `unreadOnly=true` is supported. |
| `POST /api/v1/me/notifications/{id}/read` | Recipient | Idempotently mark one notification read. |
| `POST /api/v1/me/notifications/read-all` | Recipient | Mark all caller notifications read. |
| `PUT /api/v1/me/push/device` | Any authenticated Android session | Register `{ accountId, installationId, projectId }` for this session. Returns `204`. |
| `DELETE /api/v1/me/push/device` | Any authenticated Android session | Remove the current session’s device registration. Returns `204`. |
| `GET /api/v1/health/push` | Public | Returns `UP`, `DOWN`, `CHECKING`, or `DISABLED` for FCM readiness. |
| `GET`, `POST /api/v1/me/blocks` | Any authenticated marketplace participant | List own blocks or block an account with legitimate interaction history. |
| `DELETE /api/v1/me/blocks/{accountId}` | Block owner | Remove caller-owned block; history is retained. |
| `GET`, `POST /api/v1/me/reports` | Any authenticated marketplace participant | List own reports or submit a context-validated report. |
| `GET`, `POST /api/v1/me/support-cases` | Booking/request participant | List/create support cases; `BOOKING_DISPUTE` atomically moves eligible Booking to `UNDER_REVIEW`. |
| `GET /api/v1/me/support-cases/{id}` | Booking/request participant | Participant-safe case view; admin internal note is omitted. |
| `GET`, `PUT /api/v1/me/preferences` | Any authenticated account | Own `AM`/`EN` language and in-app notification category preferences. |
| `GET /api/v1/admin/reports` | A | Paginated/filterable report queue. |
| `GET /api/v1/admin/reports/{reportId}` | A | Fetch one report, its marketplace context, and reviewer identity. |
| `POST /api/v1/admin/reports/{id}/review` | A | Move report to review/resolution/dismissal through the application service. |
| `GET /api/v1/admin/support-cases[/{id}]` | A | Paginated case queue/detail including safe internal notes. |
| `POST /api/v1/admin/support-cases/{id}/review` | A | Move case through `OPEN`, `IN_REVIEW`, `RESOLVED`, `CLOSED`. |

When sending, reuse the same `clientMessageId` and body after a timeout. The ID is scoped to the sender and conversation. A matching retry returns `201` with the original message ID. Reusing the ID with a different body returns `409 MESSAGE_IDEMPOTENCY_CONFLICT`. Send returns `409 INTERACTION_BLOCKED` for blocked pairs and `409 CONVERSATION_CLOSED` for closed conversations. Before a booking is confirmed for the pair on that request, a body containing a detected phone number, email address, or link returns `422 CONTACT_INFO_NOT_ALLOWED` without saving the message. Errors use `application/problem+json` with a top-level `code`.

Connect a native WebSocket client to `wss://lenny.tera.et/api/v1/me/chat-stream` with an `Authorization: Bearer <accessToken>` handshake header. The server sends `{"type":"CHAT_READY"}` on connection. After commit, both conversation participants receive these events.

| Type | Additional fields | Fetch after receiving |
| --- | --- | --- |
| `MESSAGE_CREATED` | `conversationId`, `messageId` | Message history |
| `CONVERSATION_CLOSED` | `conversationId` | Conversation metadata |
| `USER_BLOCKED`, `USER_UNBLOCKED` | `conversationId` | Conversation metadata. A block in the opposite direction may still apply. |

Fetch current conversation metadata and messages after reconnecting. Reconnect with a fresh access token when it expires. WebSocket frames carry IDs only.

Android push delivers generic alerts for new chat messages. Notification taps use `conversationId` to open the chat and use `accountId` to verify the active account. FCM readiness checks validate requests without sending a notification. Lenny skips queued alerts for revoked sessions, read notifications, and accounts that have disabled communication notifications.

Blocking restricts new messages, Direct Invitations, Proposals, invitation acceptance, and booking confirmation. Provider job feeds exclude jobs from either-direction blocked customers before pagination. Open invitation list and detail responses return `invitationStatus: "UNAVAILABLE"` and `isBlocked: true` while either block exists. Customer requests, customer proposal views, and both participants' booking lists and details also include `isBlocked`.

Use `isBlocked` to display restricted cards and suppress new interaction controls. Confirmed bookings retain their service status, cancellation options, and history. After the last block is removed, a still-open invitation becomes available again. Both accounts receive `MARKETPLACE_AVAILABILITY_CHANGED` notifications. Existing conversations also emit `USER_BLOCKED` or `USER_UNBLOCKED` through the chat stream. Reload marketplace cards after these updates and on reconnect. `GET /api/v1/me/blocks` continues to list blocks created by the caller.

Persistent notifications contain concise event text and entity identifiers. Support resolution records an outcome only and does not perform refunds.

## Customer profile and onboarding

| Method and path | Auth | Purpose and principal fields | Important state/errors |
| --- | --- | --- | --- |
| `GET /api/v1/customers/me/profile` | C | Return identity contact state plus `fullName`, service-area ID/name, language, photo URL, setup state and timestamps. | 404 when no profile exists. |
| `PUT /api/v1/customers/me/profile` | C | Create/replace using `fullName`, current account `email`, optional E.164 `phone`, `preferredLanguage`, and a `serviceAreaId` from `GET /api/v1/districts`. | Email cannot be changed here; a changed phone becomes unverified. New free-form IDs are rejected. The former `bole-medhanialem` ID is canonicalized to `bole`; an existing legacy ID can be retained during unrelated profile edits. |
| `GET /api/v1/customers/me/onboarding` | C | Return `setupStatus`, nested contact verification and setup requirements, actual marketplace-verification state and eligibility. | This is the canonical readiness projection. `verificationStatus` remains `PENDING`, `APPROVED`, or `REJECTED`; setup completion does not bypass approval. |

## Profile photos

| Method and path | Auth | Purpose and principal fields | Important state/errors |
| --- | --- | --- | --- |
| `PUT /api/v1/me/profile-photo` | C or P | Multipart upload with one binary part named `file`; returns `{ "profilePhotoUrl": "/api/v1/me/profile-photo?v=..." }`. JPEG and PNG are accepted up to the configured protected-upload limit (10 MiB by default). | A customer/provider profile must already exist. The backend verifies the declared type, image signature, decodability, and safe dimensions. Errors include 400 `PROFILE_PHOTO_INVALID`, 413 `PROFILE_PHOTO_TOO_LARGE`, and 415 `PROFILE_PHOTO_UNSUPPORTED_TYPE`. |
| `GET /api/v1/me/profile-photo` | Owner | Stream the caller's current photo using its stored image media type. | Bearer token required; 404 `PROFILE_PHOTO_NOT_FOUND` when unset. Returned profile URLs include a cache-version query parameter but authorization still derives only from the token. |
| `DELETE /api/v1/me/profile-photo` | Owner | Clear the photo reference and delete the protected object; returns 204. | Idempotent. Replacement/removal cleans up the prior object only after the database update commits. |
| `GET /api/v1/providers/{providerId}/profile-photo` | Public | Stream the photo only when that provider passes the existing public-discovery gate. | Pending, rejected, inactive, category-less, or photo-less providers receive 404. No storage key, bucket URL, credential, email, or phone is exposed. |

Customer and private provider profile responses return the versioned owner URL in `profilePhotoUrl`. Public provider search/detail responses return the versioned public URL and retain `profilePhotoAvailable` for older clients. Objects remain private in Supabase S3; bytes are delivered through these authorization-aware API endpoints.

## Provider profile, onboarding and availability

| Method and path | Auth | Purpose and principal fields | Important state/errors |
| --- | --- | --- | --- |
| `GET /api/v1/providers/me/profile` | P | Return caller's private professional profile plus identity-owned email/phone verification state and profile-owned `fullName`. | 404 when absent; these private contact fields never enter public discovery. |
| `PUT /api/v1/providers/me/profile` | P | Create/replace professional fields and optionally `fullName`, `email`, and E.164 `phone`. | Older bodies remain valid. Identity owns email/phone; uniqueness is enforced and a changed contact becomes unverified. |
| `GET /api/v1/providers/me/onboarding` | P | Return setup status, separate contact verification, requirements, marketplace review and eligibility. | Either verified contact satisfies contact setup; public eligibility still requires independent administrator approval. |
| `GET /api/v1/providers/me/availability` | P | Weekly schedule with `available` and day/time `ranges`. | Unset schedule is returned as unavailable. |
| `PUT /api/v1/providers/me/availability` | P | Replace the complete weekly availability document. | Validates non-overlap and time ranges; 400 on invalid schedule. |
| `POST /api/v1/providers/me/previous-work` | P | Add an optional portfolio entry with multipart `title`, `description`, and one JPEG or PNG `file`. | Repeat for up to 20 Previous Work items. Admins can preview uploaded photos during review. |

Both owner profile endpoints accept and return `dateOfBirth` (ISO `YYYY-MM-DD`, a past date) and `gender` (`MALE` or `FEMALE`). Both fields are required for setup completion and new verification submissions. Old profile update requests can omit fields already saved, and existing marketplace approvals remain valid. Onboarding returns `requirements.dateOfBirthProvided` and `requirements.genderProvided`. Both marketplace modes share these details.

## Verification and protected evidence

| Method and path | Auth | Purpose and principal fields | Important state/errors |
| --- | --- | --- | --- |
| `GET /api/v1/customers/me/verification` | C | Current customer verification submission/status/history projection. | Authentication and marketplace approval remain separate. |
| `POST /api/v1/customers/me/verification/submissions` | C | Multipart JSON `metadata` and repeated binary `files`. Returns verification with HTTP 200. | Requires complete identity evidence. |
| `GET /api/v1/providers/me/verification` | P | Current provider verification state. | Same separation from authentication. |
| `POST /api/v1/providers/me/verification/submissions` | P | Same multipart contract with optional provider supporting evidence. Returns verification with HTTP 200. | Same pending/upload constraints. |
| `GET /api/v1/admin/verifications` | A | Filter by `subjectType`, `status`, `page`, `size`; returns summaries. | Normal users receive 403. |
| `GET /api/v1/admin/verifications/{verificationId}` | A | Submission, evidence metadata, decision history, and private `applicant` details. For providers, `applicant.providerProfile` includes qualifications, professional details, and previous work. | 404 `profiles.verification_not_found`. |
| `POST /api/v1/admin/verifications/{verificationId}/decision` | A | Required `decision` (`APPROVED`/`REJECTED`), `reason` (3–2000 trimmed characters), and `submissionId` for the attempt reviewed. | Missing or invalid decision data returns 400. A stale, foreign, or otherwise ineligible attempt returns 409. |
| `GET /api/v1/verifications/evidence/{evidenceId}/content` | Owner or A | Download protected evidence with its stored media type and filename. The response is marked `Cache-Control: no-store`. | Only evidence owner or admin. Unauthorized callers receive 401/403 and an absent file record returns 404. |

Send exactly one `metadata` part as `application/json` with an `evidence` array of `{identifier, type}` objects. Add a binary `files` part with a filename for each descriptor, in the same order. Duplicate metadata, unexpected part names, and descriptor/file count mismatches are rejected. Identifiers accept 1–100 ASCII letters, digits, underscores, and hyphens, must be unique within the attempt, and are returned verbatim. Let the HTTP client generate the multipart boundary. The bearer token determines account ownership.

| Exact ID evidence type | Front | Back |
| --- | --- | --- |
| `Government ID` | Required | Required |
| `Kebele ID Card` | Required | Required |
| `Valid Passport` | Required | Omit |
| `Renewed Driver's License` | Required | Required |

Valid Passport is the only supported document type that omits `identity-back`. All other supported document types require it.

Use `identity-front` and, where required, `identity-back` with the same exact document type. Every attempt also requires `{"identifier":"selfie","type":"SELFIE"}`. Identity and selfie files accept JPEG or PNG. Providers can optionally add `CV`, `QUALIFICATION`, `CERTIFICATE`, `WORK_PHOTO`, `PORTFOLIO`, `REFERENCE`, or `OTHER` files as JPEG, PNG, or structurally valid, unencrypted PDF. Types can repeat. Give each file a distinct identifier, for example `certificate-1` and `certificate-2`. The limit is 5 MiB per file and 10 files per attempt including identity files. The default multipart request limit is 51 MiB including headers and boundaries.

Customer example with a single-sided passport:

```bash
curl -H "Authorization: Bearer $CUSTOMER_TOKEN" \
  -F 'metadata={"evidence":[{"identifier":"identity-front","type":"Valid Passport"},{"identifier":"selfie","type":"SELFIE"}]};type=application/json' \
  -F 'files=@passport.jpg;type=image/jpeg' -F 'files=@selfie.jpg;type=image/jpeg' \
  "$API_URL/api/v1/customers/me/verification/submissions"
```

Provider example with supporting evidence:

```bash
curl -H "Authorization: Bearer $PROVIDER_TOKEN" \
  -F 'metadata={"evidence":[{"identifier":"identity-front","type":"Government ID"},{"identifier":"identity-back","type":"Government ID"},{"identifier":"selfie","type":"SELFIE"},{"identifier":"certificate-1","type":"CERTIFICATE"},{"identifier":"certificate-2","type":"CERTIFICATE"},{"identifier":"work-photo-1","type":"WORK_PHOTO"}]};type=application/json' \
  -F 'files=@front.jpg;type=image/jpeg' -F 'files=@back.jpg;type=image/jpeg' \
  -F 'files=@selfie.jpg;type=image/jpeg' -F 'files=@certificate-1.pdf;type=application/pdf' \
  -F 'files=@certificate-2.pdf;type=application/pdf' -F 'files=@work.png;type=image/png' \
  "$API_URL/api/v1/providers/me/verification/submissions"
```

The POST and corresponding GET return the verification `id`, `subjectUserId`, `status`, and `currentSubmissionId`. The current attempt appears first in `submissions`, followed by historical attempts sorted by timestamp. Decisions are newest first. `currentSubmissionId` is explicitly null when there is no current attempt, including legacy records whose saved timestamp cannot identify a unique attempt. The server rejects administrative decisions until a current attempt is established. Each attempt has `id`, `submittedAt`, and `evidence`. Each evidence item includes its `id`, exact `identifier`, `type`, `originalFilename`, content metadata, and authenticated `downloadPath`. The server returns `PENDING` after a submission. An account can resubmit after rejection. Attempts and decisions remain in history, including legacy attempts without a selfie. The response retains `reviewedAt` and `decisionReason`, which the API omits when unset. The additive `rejectionReason` contains the stored decision reason while currently `REJECTED` and is explicitly JSON `null` otherwise. Clients may receive `PENDING` at registration with no `submittedAt` and no attempt.

Validation failures use the standard ProblemDetail response. Expect `400 INVALID_VERIFICATION_EVIDENCE` for missing, conflicting, duplicate, or spoofed evidence, `400 request.invalid_body` for missing/malformed parts, `413 UPLOAD_TOO_LARGE` for file or request limits, `415 UNSUPPORTED_UPLOAD_TYPE` for unsupported file MIME types, and 409 for a duplicate pending attempt or invalid transition.

## Service categories

| Method and path | Auth | Purpose and principal fields | Important state/errors |
| --- | --- | --- | --- |
| `GET /api/v1/categories` | Public | Active root categories with active children. Fresh databases seed eight Addis Ababa service roots with three children each. | Inactive categories are hidden; seeded rows remain administrator-managed. Amharic terminology requires final native-speaker/product review. |
| `GET /api/v1/categories/{categoryId}` | Public | One active category and children. | 404 for missing/inactive category. |
| `GET /api/v1/admin/categories` | A | All categories, including inactive. | 403 for non-admin. |
| `POST /api/v1/admin/categories` | A | `name`, optional localized name/description and `parentId`; returns category. | Supports roots and one child level; 409 duplicate. |
| `PATCH /api/v1/admin/categories/{categoryId}` | A | Partial names/description/`active` update. | 404 absent; 409 duplicate/invalid hierarchy. |
| `GET /api/v1/providers/me/categories` | P | Provider's selected category projections. | Caller-scoped. |
| `PUT /api/v1/providers/me/categories` | P | Replace selection using `categoryIds`; returns categories. | IDs must be valid active service categories. |

## Provider discovery and comparison

| Method and path | Auth | Purpose and principal fields | Important state/errors |
| --- | --- | --- | --- |
| `GET /api/v1/providers` | Public | Filter by `categoryId`, `serviceArea`, `gender`, `available`, `minExperience`, `minRating`, requested date/time, `pricingText`, `sort`, `page`, `size`. | Only approved, eligible providers. Service area uses the same district and citywide coverage rules as the job feed. Unrated providers return `averageRating=null` and `ratingCount=0`. |
| `GET /api/v1/providers/{providerId}` | Public | Public provider projection, categories and availability summary. | 404 when provider is not marketplace-public. |
| `GET /api/v1/providers/compare?ids=...` | Public | Compare 2–5 approved providers without ranking. | 400 invalid count; 404 any non-public provider. |

`PublicProviderResponse.gender` is `MALE`, `FEMALE`, or `null`. Profiles with no saved gender return `null` and appear when browsing without a gender filter. The optional `gender` query accepts the two values case-insensitively and filters before ranking and pagination. Unsupported values return `400 CATEGORY_INVALID`. Date of birth, contact details, and exact location are private.

Discovery, comparison, and public detail include a `reliability` object.
`completedBookings` and `eligibleConcludedBookings` are lifetime counts.
The eligible sample includes completed bookings and provider-initiated cancellations.
`completionRate` is a fraction from 0 to 1 and appears once five eligible bookings have concluded.
`typicalInvitationResponseSeconds` is the median time to an explicit accept or decline for invitations created in the last 90 days.
It appears after three responses. The response also includes `invitationResponseSampleSize` and `invitationResponseWindowDays`.

## Customer requests and attachments

| Method and path | Auth | Purpose and principal fields | Important state/errors |
| --- | --- | --- | --- |
| `POST /api/v1/customers/me/requests` | C | Create `DIRECT_INVITATION` or private `JOB_POSTING`; request includes category, description, location, scheduling/budget and invited provider where applicable. | Customer must be eligible; direct target must be eligible; 403/409 business errors. |
| `GET /api/v1/customers/me/requests` | C | Page through caller-owned requests (`page`, `size`). | Never returns another customer's request. |
| `GET /api/v1/customers/me/requests/{requestId}` | C | Owner projection with private exact location and attachments. | 403 ownership, 404 absent. |
| `PATCH /api/v1/customers/me/requests/{requestId}` | C | Update mutable draft/request fields defined by `UpdateServiceRequestRequest`. | Only permitted states are editable; 409 invalid state. |
| `POST /api/v1/customers/me/requests/{requestId}/cancel` | C | Cancel an owner request; returns updated request. | State transition rules enforced; 409 invalid state. |
| `POST /api/v1/customers/me/requests/{requestId}/request-publication` | C | Move a job draft to `AWAITING_POSTING_FEE`. | Does not publish; only eligible job drafts; 409 otherwise. |
| `POST /api/v1/customers/me/requests/{requestId}/attachments` | C | Multipart `file`; returns protected attachment metadata/download URL. | Owner only; type/size restrictions produce 413/415. |
| `GET /api/v1/requests/attachments/{attachmentId}/content` | Owner, invited P, or A | Stream authorized protected attachment bytes. | 403 `requests.attachment_access_denied`; exact storage key/path is not exposed. |

## Direct invitations

| Method and path | Auth | Purpose and principal fields | Important state/errors |
| --- | --- | --- | --- |
| `GET /api/v1/providers/me/invitations` | P | Page caller's invitations with privacy-safe request details. | Invited provider only. |
| `GET /api/v1/providers/me/invitations/{invitationId}` | P | One caller-owned invitation. | 403 ownership; 404 absent. |
| `POST /api/v1/providers/me/invitations/{invitationId}/accept` | P | Mark interest accepted; returns invitation state. | Provider must remain eligible and invitation pending; no proposal/Booking is created. |
| `POST /api/v1/providers/me/invitations/{invitationId}/decline` | P | Decline a pending invitation. | 409 if no longer pending. |

## Posting Fee and payment webhook

| Method and path | Auth | Purpose and principal fields | Important state/errors |
| --- | --- | --- | --- |
| `GET /api/v1/customers/me/requests/{requestId}/posting-fee` | C | Amount, currency, latest transaction and publication status. | Owner only; request must be a job posting. |
| `POST /api/v1/customers/me/requests/{requestId}/posting-fee/payments` | C | Initiate through configured payment port; returns transaction/provider reference/next action. | Requires awaiting-fee state; 503 unavailable provider; duplicate-paid is 409. |

When the customer proceeds from job details to the payment screen, call
`POST /api/v1/customers/me/requests/{requestId}/request-publication`, then
`GET /api/v1/customers/me/requests/{requestId}/posting-fee`. With CBE active,
the fee response identifies `paymentProvider: "cbe"` and includes the receiver account
and name. After the payer transfers the fee, submit `bankAccount` (payer's 13-digit
CBE account) and `transactionReference` (FT number) to `posting-fee/payments`.
Poll `posting-fee` for the pending status and `verificationRetryAt`. Temporary failures
retry after 45 seconds, then 90 seconds, then 15 minutes, each measured after the
previous check. The job is published and the customer notified when the receipt verifies.
The Hetzner workflow temporarily skips CBE receipt timestamp comparisons. Set the GitHub
Actions variable `CBE_ENFORCE_RECEIPT_TIME_WINDOW` to `true` and redeploy to restore them.
| `POST /api/v1/payment-webhooks/{provider}` | Provider-signed | Raw JSON plus provider signature headers; returns processing/idempotency result. | Adapter verifies signature, amount, currency and reference; 401 invalid callback. Not a user JWT endpoint. |

Successful verified callbacks atomically mark payment paid and publish the job `OPEN`. Callback replay is idempotent. The `local-test` adapter is non-production only; no production payment provider is bundled.

## Provider job feed

| Method and path | Auth | Purpose and principal fields | Important state/errors |
| --- | --- | --- | --- |
| `GET /api/v1/providers/me/jobs` | P | Page category-matched `OPEN` jobs with privacy-safe details. | Provider must be eligible; exact location/contact remain hidden. |
| `GET /api/v1/providers/me/jobs/{requestId}` | P | One accessible open job. | 403 for a category or area mismatch; 404 if the job is closed or absent. |

## Proposals

| Method and path | Auth | Purpose and principal fields | Important state/errors |
| --- | --- | --- | --- |
| `POST /api/v1/providers/me/requests/{requestId}/proposals` | P | Submit `proposedPrice`, `expectedTimeline`, `providerMessage`, and optional `conditions`; returns proposal. | Accepted invitation or eligible open job; one proposal/provider/request; 409 violations. |
| `POST /api/v1/providers/me/proposals/{proposalId}/withdraw` | P | Withdraw caller's pending proposal. | 403 owner, 404 absent, 409 non-pending. |
| `GET /api/v1/customers/me/requests/{requestId}/proposals` | C | List proposals for caller-owned request. | Owner only; exposes proposal/provider public data, not credentials. |
| `GET /api/v1/customers/me/proposals/{proposalId}` | C | Detail for proposal on caller-owned request. | 403 owner; 404 absent. |
| `POST /api/v1/customers/me/proposals/{proposalId}/reject` | C | Reject a pending proposal; returns updated proposal. | 409 non-pending. |

## Booking confirmation and participant access

| Method and path | Auth | Purpose and principal fields | Important state/errors |
| --- | --- | --- | --- |
| `POST /api/v1/customers/me/proposals/{proposalId}/accept` | C | Supply offset-aware `scheduledStart` to accept the proposal and confirm the booking. The scheduling window defaults to one hour if `scheduledEnd` is omitted. | Rechecks ownership, account and marketplace eligibility, category relationship, weekly availability, and conflicts. Errors include `PROPOSAL_NOT_ACCEPTABLE`, `REQUEST_ALREADY_HAS_BOOKING`, `BOOKING_SCHEDULE_INVALID`, `PROVIDER_NOT_AVAILABLE`, and `BOOKING_SCHEDULE_CONFLICT`. |
| `GET /api/v1/customers/me/bookings` | C | Page through caller-owned Bookings, newest confirmation first; optional `status` filter. | `page` is zero-based; `size` is 1–100. Completed/cancelled history is retained. |
| `GET /api/v1/customers/me/bookings/{bookingId}` | C | Retrieve the caller's customer Booking projection. | 404 absent; 403 for an unrelated account; 410 when a participant deleted their account. |

Both booking response types include `canProposeReschedule`, the latest
`reschedule` (when one exists), and `cancelledBy` (when cancelled).
Use either customer or provider booking path as the base for the routes below.

| Method and suffix | Purpose |
| --- | --- |
| `POST /{bookingId}/reschedule` | Either participant proposes `scheduledStart` (ISO-8601 with offset) and optional `reason`. |
| `POST /{bookingId}/reschedule/{rescheduleId}/respond` | Send `{"decision":"ACCEPT"}`, `DECLINE`, or `WITHDRAW`. The other participant may accept or decline, and the proposer may withdraw. |
| `POST /{bookingId}/cancel` | The provider sends a required `reason` up to 500 characters. The existing customer cancellation remains available. |

The response includes the proposed start/end, proposer role, timestamps, status, and
`allowedDecisions`. Rescheduling applies to confirmed bookings before their scheduled
start. It keeps the same duration and number of weekly sessions. The existing
reservation remains in effect until the other participant accepts and availability
is rechecked. A proposal expires after 48 hours or at either the old or proposed
start time, whichever comes first. Provider cancellation applies to confirmed
bookings only and notifies the customer through the in-app notification system.
| `GET /api/v1/providers/me/bookings` | P | Page through Bookings assigned to the caller; optional `status` filter. | Only the selected provider has rows. Later eligibility changes do not erase confirmed history. |
| `GET /api/v1/providers/me/bookings/{bookingId}` | P | Selected-provider projection including exact location and customer phone. | Losing/unrelated providers receive 403 `BOOKING_NOT_OWNED`. |

Confirmation is one database transaction: lock Proposal/request/provider schedule, recheck eligibility and weekly availability, detect half-open interval conflicts, insert the `CONFIRMED` Booking, accept the selected Proposal, reject competing pending Proposals, set the request to `PROVIDER_SELECTED`, and record activity. Any failure rolls back every step. The same successful Proposal is idempotent and returns its existing Booking; another Proposal cannot be accepted for that request. Currency is currently the platform's ETB proposal currency.

## Booking lifecycle

| Method and path | Auth | Transition | Important state/errors |
| --- | --- | --- | --- |
| `POST /api/v1/providers/me/bookings/{bookingId}/start` | P | `CONFIRMED -> IN_PROGRESS`; records `startedAt`. | Selected active provider only. Repeating at `IN_PROGRESS` is idempotent; other states return `BOOKING_INVALID_TRANSITION`. |
| `POST /api/v1/providers/me/bookings/{bookingId}/report-complete` | P | `IN_PROGRESS -> COMPLETION_PENDING`; records `providerReportedCompleteAt`. | Selected active provider only; repeating at target is idempotent. |
| `POST /api/v1/customers/me/bookings/{bookingId}/confirm-completion` | C | `COMPLETION_PENDING -> COMPLETED`; records `completedAt`. | Booking customer only; repeating at `COMPLETED` is idempotent. |
| `POST /api/v1/customers/me/bookings/{bookingId}/cancel` | C | `CONFIRMED -> CANCELLED`; optional `reason` up to 500 characters. | Pre-service customer cancellation only. Records actor/timestamp and releases the interval. |

Booking detail DTOs include lifecycle timestamps and privacy-safe `statusHistory` entries (`fromStatus`, `toStatus`, actor context, timestamp, optional reason). History is append-only. `CANCELLED` is the sole non-blocking state; completed/cancelled records remain queryable. Provider cancellation and dispute intake are not exposed because approved policy/category requirements are still ambiguous.

## Reciprocal feedback and public ratings

| Method and path | Auth | Purpose and important behavior |
| --- | --- | --- |
| `POST /api/v1/customers/me/bookings/{bookingId}/provider-feedback` | C | Submit one 1–5 rating and optional comment for the provider after this customer's Booking is `COMPLETED`. |
| `POST /api/v1/providers/me/bookings/{bookingId}/customer-feedback` | P | Submit one 1–5 ease-of-working rating and optional comment for the customer after this provider's Booking is `COMPLETED`. |
| `GET /api/v1/providers/{providerId}/reviews` | Public | Paginated visible customer-to-provider reviews with the fixed privacy-safe reviewer label `Verified customer`. |
| `GET /api/v1/admin/feedback` | A | Paginated moderation view retaining original feedback and audit fields. |
| `POST /api/v1/admin/feedback/{feedbackId}/moderation` | A | Hide or restore public feedback with an optional moderation reason; records actor/time without deleting evidence. |

Only visible customer-to-provider feedback contributes to `averageRating` and `ratingCount`. Feedback is unique per Booking/direction at both application and database levels. Other Booking states, unrelated accounts, duplicate submissions, and scores outside 1–5 are rejected.

## Administrator reporting and account operations

| Method and path | Auth | Purpose and important behavior |
| --- | --- | --- |
| `GET /api/v1/admin/dashboard` | A | Current account, verification, category, request, Booking, Posting Fee, report/support, and provider-rating aggregates. |
| `GET /api/v1/admin/audit-events` | A | Combined safe activity/audit events ordered newest-first; supports `actorId`, `eventType`, `page`, and `size`. |
| `POST /api/v1/admin/accounts/{accountId}/status` | A | Change account status through Identity; revokes refresh sessions, invalidates access credentials, and audits the action. Self-status changes are denied. |

Reporting is read-only SQL projection infrastructure. Audit output excludes secrets, message bodies, support/report descriptions, evidence contents, and payment callback payloads.

## Advisory category suggestion

`POST /api/v1/customers/me/category-suggestions` accepts `{ "description": "..." }` and returns a validated active category ID/name, optional confidence/explanation, and `advisory=true`. It requires `CUSTOMER`. The response is never persisted and never creates or edits a request; the customer-selected category remains authoritative.

The integration is disabled by default and tests use a deterministic stub. Invalid/inactive/malformed model output returns `AI_SUGGESTION_INVALID`; provider unavailability returns `AI_SUGGESTION_UNAVAILABLE`. Provider/model internals and keys are never returned.

## Explicitly absent

There is no provider service-payment, escrow, wallet, payout, automatic final-pricing, government/background-checking, or autonomous AI decision API.
