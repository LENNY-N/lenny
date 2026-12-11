# Frontend integration — onboarding, discovery, and requests

All endpoints use `/api/v1`, JSON camelCase fields, bearer access tokens, `application/problem+json` errors, and `X-Correlation-ID`. Swagger UI is available locally at `/swagger-ui.html`; the OpenAPI JSON is `/v3/api-docs`.

The checked-in snapshot is `docs/openapi.json`. With a local backend running, refresh it using `./scripts/export-openapi.ps1`.

## Onboarding state

Use these endpoints instead of inferring state from missing profile fields:

- `GET /customers/me/onboarding`
- `GET /providers/me/onboarding`

Provider example:

```json
{
  "accountStatus": "ACTIVE",
  "role": "SERVICE_PROVIDER",
  "setupStatus": "COMPLETE",
  "setupComplete": true,
  "verificationStatus": "PENDING",
  "verificationSubmittedAt": "2026-11-06T09:00:00Z",
  "marketplaceEligible": false,
  "contactVerification": { "emailVerified": true, "phoneVerified": false },
  "requirements": {
    "fullNameProvided": true,
    "professionalProfileProvided": true,
    "requiredContactVerified": true
  }
}
```

`setupComplete` never implies verification approval. A provider remains private/ineligible while `PENDING` or `REJECTED`.

Customer and provider onboarding return `setupStatus` (`NOT_STARTED`, `IN_PROGRESS`, or `COMPLETE`), separate `emailVerified`/`phoneVerified` flags, and explicit requirements. `requiredContactVerified` is true when either email or phone is verified. A Google-verified email counts; merely supplying a phone does not. Marketplace `APPROVED` remains separate and is still required for public provider discovery.

Native email registration now sends a verification link and leaves `emailVerified=false`. The initial registration session may be used for allowed onboarding calls, but subsequent password login returns `identity.email_not_verified` until either email verification endpoint succeeds. Do not infer verification from account creation. Legacy accounts retain their prior login compatibility without being falsely marked verified.

Phone-only registration/login is public and pre-authenticated: request `/api/v1/auth/phone/otp`, verify at `/api/v1/auth/phone/otp/verify`, then consume the returned `verificationToken` exactly once at `/api/v1/auth/register/phone/customers`, `/api/v1/auth/register/phone/service-providers`, or `/api/v1/auth/login/phone`. The token is not a bearer token. Phone-only account responses omit the nullable `email` field under the API's non-null JSON policy.

## Profiles and availability

| Method | Path | Role |
| --- | --- | --- |
| `GET` | `/districts` | Public |
| `GET`, `PUT` | `/customers/me/profile` | `CUSTOMER` |
| `GET`, `PUT` | `/providers/me/profile` | `SERVICE_PROVIDER` |
| `GET`, `PUT` | `/providers/me/availability` | `SERVICE_PROVIDER` |
| `PUT`, `GET`, `DELETE` | `/me/profile-photo` | Authenticated customer or provider |

Populate the customer district selector from `GET /districts`. It returns exactly the 11 Addis Ababa district-level areas as `{id, name, city}` in display order. Submit the selected `id` as `serviceAreaId`; do not submit a neighborhood label or free-form location.

Customer profile PUT accepts `fullName`, the authenticated account `email`, optional E.164 `phone`, `preferredLanguage`, and the selected district `serviceAreaId`. Email is an identity assertion and cannot be changed through the customer profile endpoint. Adding or replacing a phone resets `phoneVerified` to false. GET composes these profile fields with identity-owned contact verification and returns the district display name as `serviceAreaName`.

Provider profile PUT additionally accepts optional `fullName`, `email`, and E.164 `phone`. They are optional so older clients remain valid. Identity remains authoritative for email/phone; changing either clears only that contact's verification and uniqueness is enforced. The private GET returns those contact fields and verification flags. Public discovery adds only the nullable photo URL described below and never exposes email or phone.

### Profile photo mobile integration

Create the customer or provider profile first, then upload one file using `multipart/form-data`. The part name must be `file`; do not send a base64 JSON field and do not manually set the multipart boundary.

```http
PUT /api/v1/me/profile-photo
Authorization: Bearer <access-token>
Content-Type: multipart/form-data; boundary=<generated-by-client>

file=<JPEG or PNG binary>
```

Success is `200`:

```json
{ "profilePhotoUrl": "/api/v1/me/profile-photo?v=8e22f4b8-5c50-4f42-9fdf-9db675e152ef" }
```

Prefix the relative URL with the configured API origin and load it with the same bearer token. `GET /me/profile-photo` returns raw image bytes; it is not JSON and is marked `Cache-Control: no-store`. Profile GET responses return the latest URL. `DELETE /me/profile-photo` needs only the bearer token and returns `204`; it is safe to repeat.

Public provider search/detail responses include `profilePhotoUrl` only when a photo exists. Load that URL without a token. It resolves through `GET /providers/{providerId}/profile-photo`, which returns bytes only while the provider remains publicly discoverable. The version query allows safe caching when a photo is replaced. Do not construct Supabase URLs or store internal object identifiers separately.

Client-side image selection should limit JPEG/PNG and the documented 10 MiB default, but server validation remains authoritative. Handle `PROFILE_PHOTO_INVALID` (400), `PROFILE_PHOTO_TOO_LARGE` (413), `PROFILE_PHOTO_UNSUPPORTED_TYPE` (415), and `PROFILE_PHOTO_NOT_FOUND` (404).

## Previous Work photos

Use `POST /providers/me/previous-work` with a provider bearer token and multipart form parts `title`, `description`, and `file` (JPEG or PNG). Create the provider profile first. The API returns `201` with the saved entry and its relative `imageUrl`. It appends the entry to `previousWork`, so the app can refresh the profile or add the response to its list. Previous Work supports up to 20 items. Convert HEIC photos to JPEG before upload.

Resolve `imageUrl` against the API origin. The provider can preview it with their token. The image is publicly available when the provider's profile is discoverable. Photos are removed from public access when their entry is deleted. When editing with `PUT /providers/me/profile`, retain the returned relative URL for any uploaded photo you want to keep. Omit `previousWork` to leave that section as it is.

## Phone OTP verification

1. Save the E.164 phone on the authenticated profile.
2. `POST /me/contact-verification/phone/otp` with `{ "phone": "+251..." }`.
3. Store the returned `challengeId`; the response never contains the code.
4. `POST /me/contact-verification/phone/otp/verify` with `{ "challengeId": "...", "code": "123456" }`.

Codes expire in five minutes, may be used once, and are tied to both the authenticated account and its current phone. Respect `resendAvailableAt`; the backend also enforces attempt and hourly account/phone limits. A `202` request response means Tera accepted the SMS for queuing, not that the handset received it and not that the phone is verified.

For registration/login before an account exists, use the public `/auth/phone/otp` pair described above. It applies the same five-minute code expiry and five-attempt cap plus per-phone and client-fingerprint throttling. Successful verification returns a single-use exchange token valid for ten minutes. Do not store it after consumption.

## Email verification

- `POST /api/v1/auth/email/verification/resend` accepts `{ "email": "..." }`. A `202` acknowledges processing. Show the same response for all addresses.
- `POST /api/v1/auth/email/verify` accepts `{ "email": "...", "code": "<six digits>" }`. Keep the code as a string so leading zeros are preserved.
- Codes expire after five minutes, can be used once, and lock after five incorrect attempts. Wait at least 60 seconds before offering resend. Keep codes and credentials out of logs and analytics.

Compatibility: the former documented `bole-medhanialem` request value is accepted and stored as canonical `bole`. Existing profiles with any other legacy service-area ID remain readable and may retain that same value during unrelated edits, but changing the area requires selecting a canonical ID from `GET /districts`.

Availability is a weekly template. `available` is a global switch; `ranges` contain `dayOfWeek`, `startTime`, and `endTime`. Times use local wall-clock values intended for Addis Ababa. Booking conflicts are intentionally not represented yet.

## Verification submission

Save `dateOfBirth` as `YYYY-MM-DD` and `gender` as `MALE` or `FEMALE` through the existing customer or provider profile PUT before submitting verification. Use the owner profile response to prefill the fields. The onboarding response lists missing values in `requirements.dateOfBirthProvided` and `requirements.genderProvided`.

Current state:

- `GET /customers/me/verification`
- `GET /providers/me/verification`

Submit evidence using `multipart/form-data`:

- `POST /customers/me/verification/submissions`
- `POST /providers/me/verification/submissions`

Parts:

1. Exactly one `metadata` part with media type `application/json`
2. One or more binary `files` parts, each with a filename

The server rejects other multipart fields. The descriptor and file lists are matched by position:

```json
{
  "evidence": [
    { "identifier": "identity-front", "type": "Government ID" },
    { "identifier": "identity-back", "type": "Government ID" },
    { "identifier": "selfie", "type": "SELFIE" },
    { "identifier": "certificate-1", "type": "CERTIFICATE" },
    { "identifier": "certificate-2", "type": "CERTIFICATE" }
  ]
}
```

Providers can select multiple optional supporting files. Keep each identifier unique and match files to descriptors by position. For a customer, send identity and selfie only. Valid Passport is the only supported document type that omits `identity-back`. Use JPEG or PNG for identity and selfie files, and JPEG, PNG, or PDF for provider supporting evidence. The limit is 5 MiB per file, at most 10 files, and 51 MiB for the encoded request by default. See the [verification API contract](API_REFERENCE.md#verification-and-protected-evidence) for exact type strings, examples, and supported errors.

An initial registration returns `status=PENDING` with no `submittedAt`. Successful upload sets `submittedAt` and echoes the submitted identifiers exactly. Match returned evidence by identifier. Read `rejectionReason` when the current status is `REJECTED`. For other statuses that field is JSON `null`. A second submission while pending returns `VERIFICATION_ALREADY_PENDING`. Rejected users can resubmit, and earlier attempts remain readable. Evidence files use the authenticated `downloadPath` and include a no-store response header.

## Administration

| Method | Path |
| --- | --- |
| `GET` | `/admin/verifications?subjectType=CUSTOMER&status=PENDING&page=0&size=20` |
| `GET` | `/admin/verifications/{verificationId}` |
| `POST` | `/admin/verifications/{verificationId}/decision` |

Only administrators may call these endpoints. The detail response includes `applicant` with the submitted account's contact details, date of birth, and gender. For providers, use `applicant.providerProfile` to display professional details, qualifications, and previous work. Request uploaded work photos with the admin bearer token.

Decision request

```json
{
  "decision": "APPROVED",
  "reason": "Submitted verification information reviewed.",
  "submissionId": "de7104c1-2ee6-476c-b8f2-797b8659567e"
}
```

Use the ID of the exact submission displayed to the reviewer. A missing ID returns 400. A stale ID, an ID from another verification, or an attempt that has already been decided returns 409. Reload the verification and review the current evidence after a conflict. Decision history is append-only. A rejected user must submit again before another decision.

## Protected evidence

`GET /verifications/evidence/{evidenceId}/content` is allowed only to the evidence owner or an administrator. A cross-user attempt returns `403` with `FORBIDDEN_VERIFICATION_ACCESS`.

## Important error codes

- `PROFILE_INVALID`
- `INVALID_AVAILABILITY_RANGE`
- `VERIFICATION_ALREADY_PENDING`
- `VERIFICATION_NOT_FOUND`
- `INVALID_VERIFICATION_TRANSITION`
- `FORBIDDEN_VERIFICATION_ACCESS`
- `UNSUPPORTED_UPLOAD_TYPE`
- `UPLOAD_TOO_LARGE`

Verification means platform review of submitted information only. The UI must not describe it as a government background check, criminal-record check, competence guarantee, or safety guarantee.

## Service categories

Public, active-only browsing requires no access token:

- `GET /categories`
- `GET /categories/{categoryId}`

Each category contains one stable ID, `name.en`, `name.am`, an optional description, and `subcategories`. The hierarchy is intentionally limited to root category plus one subcategory level.

Fresh databases contain eight practical root categories (Plumbing, Electrical, House Cleaning, Carpentry, Painting, Appliance Repair, Air Conditioning/Refrigeration, and General Maintenance), each with three subcategories. The rows are normal database records and remain editable by administrators. The Amharic service terminology is a reviewed engineering draft and should receive final native-speaker/product review before marketing use.

Administrator operations require `ADMIN`:

- `POST /admin/categories`
- `PATCH /admin/categories/{categoryId}`
- `GET /admin/categories`

English names are unique case-insensitively within the same parent. Deactivation is preferred to deletion. Providers configure one or more active categories with `GET|PUT /providers/me/categories`.

## Approved-provider discovery

- `GET /providers`
- `GET /providers/{providerId}`
- `GET /providers/compare?ids=<uuid>&ids=<uuid>`

Discovery query parameters:

- `categoryId` — a root matches itself and active children.
- `serviceArea` — case-insensitive text match.
- `available` — weekly availability switch.
- `minExperience` — 0–80.
- `requestedDate`, with optional paired `startTime` and `endTime` — weekly schedule hint.
- `pricingText` — case-insensitive match against the permitted pricing summary.
- `minRating` — 1–5; filters on visible customer-to-provider feedback aggregates.
- `sort` — `updatedAt,asc|desc`, `experience,asc|desc`, or `rating,asc|desc`.
- `page`, `size` — stable `PageResponse`, maximum size 100.

Only approved providers with active accounts and at least one active category appear. Pending, rejected, deactivated, and inactive-category-only providers return no public profile. Public responses never contain email, phone, exact address, evidence, moderation notes, or protected-object keys. Unrated providers return `averageRating=null` and `ratingCount=0`—do not render a fabricated zero-star score.

Availability is a discovery hint, not a reservation. Booking must recheck availability later.

## Service Requests

Customer endpoints require `CUSTOMER` and derive customer identity from the bearer token:

- `POST /customers/me/requests`
- `GET /customers/me/requests`
- `GET|PATCH /customers/me/requests/{requestId}`
- `POST /customers/me/requests/{requestId}/request-publication`
- `POST /customers/me/requests/{requestId}/cancel`
- `POST /customers/me/requests/{requestId}/attachments` as multipart part `file`

`type` is explicit: `DIRECT_INVITATION` or `JOB_POSTING`. Money is decimal, never floating point. A time window must supply both times with start before end. The backend enforces customer eligibility even if the frontend displays the action.

### Direct Invitation

`providerId` is required. The provider is rechecked for marketplace eligibility and category assignment. Creation atomically creates an `OPEN` request plus a `PENDING` invitation; there is no Posting Fee.

Providers retrieve only invitations addressed to them:

- `GET /providers/me/invitations`
- `GET /providers/me/invitations/{invitationId}`

The provider projection includes general area and request details but structurally omits `exactLocation`, customer ID, phone, and email. Explicit request attachments are accessible to the invited provider through `GET /requests/attachments/{attachmentId}/content`.

### Job Posting draft

Job Postings must omit `providerId`. Creation starts at `DRAFT`. `request-publication` changes it only to `AWAITING_POSTING_FEE`; `postingFeeRequired=true` and `published=false` make the frontend state explicit. Editing material data while awaiting payment returns the request to `DRAFT`.

Unpaid drafts remain private. The provider job feed described below exposes a Job Posting only after verified Posting Fee success changes it to `OPEN`.

### Privacy and attachments

Customer request responses contain `exactLocation`; provider invitation responses use a different DTO and cannot serialize it. Attachment responses expose IDs and authorized download paths, never storage keys. Defaults remain PDF/JPEG/PNG and 10 MiB, controlled by deployment configuration.

New error codes include `CATEGORY_NOT_FOUND`, `CATEGORY_INACTIVE`, `CATEGORY_DUPLICATE`, `PROVIDER_NOT_PUBLICLY_AVAILABLE`, `PROVIDER_NOT_MARKETPLACE_ELIGIBLE`, `CUSTOMER_NOT_MARKETPLACE_ELIGIBLE`, `REQUEST_NOT_FOUND`, `REQUEST_NOT_OWNED`, `INVALID_REQUEST_TYPE`, `INVALID_REQUEST_STATE`, `INVALID_BUDGET_RANGE`, `INVALID_SERVICE_DATE`, `INVITATION_NOT_FOUND`, `FORBIDDEN_REQUEST_ATTACHMENT_ACCESS`, and `UNSUPPORTED_PROVIDER_SORT`.

## Posting Fee and Job Publication

Job Posting publication now follows:

1. Create `JOB_POSTING` → `DRAFT`.
2. Request publication → `AWAITING_POSTING_FEE`.
3. `GET /customers/me/requests/{requestId}/posting-fee` returns the configured amount/currency and current transaction state.
4. `POST /customers/me/requests/{requestId}/posting-fee/payments` creates or resumes a `PENDING` transaction and returns provider-neutral `nextAction` data.
5. A verified bank receipt or an authenticated payment-provider webhook atomically marks the payment `SUCCESSFUL` and opens the job.

With CBE enabled, submit `{"bankAccount":"<13-digit payer account>","transactionReference":"<FT reference>"}` to the existing payments route. The backend uses its configured receiver account to look up the PDF and compares the visible payer digits, receiver, transfer amount, currency, and date. The response starts at `PENDING`. Poll the status endpoint or listen for the in-app `PAYMENT_VERIFIED` notification. The worker retries temporary failures 45 seconds, 90 seconds, then 15 minutes after each failed check. A final failure is exposed as `transactionStatus=FAILED` with a `failureCode`. The customer can submit corrected details on the same posting. A verified transfer can fund one posting.

Poll the status endpoint after completing `nextAction` for other gateways. Historical transactions retain their own amount and currency if configuration later changes.

The default payment provider is `unavailable`; initiation returns `PAYMENT_PROVIDER_UNAVAILABLE`. The deterministic signed `local-test` adapter is for automated/local testing only, is never enabled silently, and cannot be created under the `prod` profile.

Webhook endpoints are provider infrastructure, not frontend APIs. Frontends must not call them or synthesize payment success.

## Provider Job Posting feed

- `GET /providers/me/jobs?page=0&size=20`
- `GET /providers/me/jobs/{requestId}`

Only active, marketplace-approved providers may use the feed. Results contain only `OPEN` Job Postings matching active category assignments and service area. An Addis Ababa district name or slug matches that district even when the profile also mentions the city. A citywide Addis Ababa service area matches known city districts. Unknown areas match only when the normalized names are equal. `DRAFT`, `AWAITING_POSTING_FEE`, and `CANCELLED` requests are invisible.

Provider job DTOs include service description, general area, schedule preference, budget, constraints, and explicitly attached request files. They never contain exact location, customer email/phone, verification data, or storage keys.

## Direct Invitation responses

A successfully sent Direct Invitation now has request `status=OPEN` and invitation `status=PENDING`; it never requires a Posting Fee.

- `POST /providers/me/invitations/{invitationId}/accept`
- `POST /providers/me/invitations/{invitationId}/decline`

Invitation states are `PENDING`, `ACCEPTED`, `DECLINED`, `WITHDRAWN`, and `EXPIRED`. Customer cancellation reuses the existing request cancellation operation and changes a pending invitation to `WITHDRAWN`.

`ACCEPTED` means the provider is interested. It does not reserve time, create a Proposal, agree a final price, or create a Booking. The provider submits a separate Proposal.

Automatic expiration timing is deferred because no approved duration exists.

## Proposals

Provider operations:

- `POST /providers/me/requests/{requestId}/proposals`
- `POST /providers/me/proposals/{proposalId}/withdraw`

Customer review:

- `GET /customers/me/requests/{requestId}/proposals`
- `GET /customers/me/proposals/{proposalId}`
- `POST /customers/me/proposals/{proposalId}/reject`

For Direct Invitations, the invitation must first be `ACCEPTED`. For Job Postings, the request must be `OPEN` and the provider must satisfy active-account, approval, category, and general-area eligibility.

One Proposal is permitted per provider/request. A `PENDING` Proposal may become `REJECTED` or `WITHDRAWN`; `EXPIRED` is reserved for a future configured policy. Resubmission after withdrawal or rejection is not implemented pending product confirmation.

## Proposal acceptance and Booking confirmation

The customer confirms a provider by calling `POST /customers/me/proposals/{proposalId}/accept` with an ISO-8601 offset-aware `scheduledStart`. The backend reserves one hour for availability and conflict checks when the optional `scheduledEnd` is omitted. The reservation end represents a scheduling window rather than the service completion time. The backend derives the customer, provider, request, and statuses.

For tutoring and house cleaning, the provider can submit a total price for 2 to 12 weekly sessions by setting `weeklyOccurrences` on the proposal. The customer chooses the first start time at acceptance. An optional `weeklyOccurrences` in the acceptance payload must match the quote. Booking responses include `sessions` with every scheduled start and end. The backend reserves all sessions for the same day and local time each week. Cancellation, completion, and reviews apply to the whole series.

For a job posting or direct invitation, continue sending `generalArea` and supply `exactLocation`, an HTTPS Google Maps `locationUrl`, or both. A draft update can replace the link or clear it with an empty string if an address remains. The customer request and booking responses return the saved location fields when present. For confirmed bookings, the selected provider can use `locationUrl` for Open location. The provider job feed and invitation responses contain only the general area.

The response is a `CONFIRMED` Booking. The operation is atomic and rechecks both accounts, marketplace eligibility, category relationship, current weekly availability, and existing Booking conflicts. Intervals are half-open, so `10:00–11:00` may be followed by `11:00–12:00`. A repeated successful request for the same Proposal returns the same Booking; disable double taps for UX, but do not depend on the UI for correctness.

Use `GET /customers/me/bookings` and `GET /customers/me/bookings/{bookingId}` for customer views. Use the separate provider endpoints under `/providers/me/bookings`; only the selected provider receives exact location and customer phone after confirmation. Losing providers never receive those fields. Discovery requests with a date/time automatically exclude overlapping confirmed Bookings, but the accept operation remains authoritative.

For the provider's Current Jobs tab, call `GET /providers/me/bookings?current=true` with the provider's access token. It pages confirmed, in-progress, and completion-pending bookings in scheduled order. Show `parentCategory.name` and `category.name` in the selected language, followed by `title` and `customerName` when available. Use `generalArea` for the location above the time, `scheduledLocalStart` for the time in `scheduledTimeZone`, and `agreedPrice` with `currency`. Display the `CONFIRMED` status as Scheduled. Open View Details by booking `id` to retrieve the same fields and the participant-only address. Customer request creation and draft updates accept an optional `title`. Older bookings use the first line of the description as their title.

Provider job and invitation responses include `customerId`, `customerName` when set, and `customerProfileUrl`. Follow that URL with the provider's access token. It returns the customer's `fullName`, `generalArea`, `district`, `profilePhotoUrl`, `averageRating`, and `reviewCount`. Send the bearer token when loading the photo. A missing photo or average rating is returned as `null`. Districts include an English `name` and Amharic `nameAm` under the same stable ID.

An invitation remains actionable while the provider accepts interest or sends a proposal. Once the customer confirms a booking, other open invitations from that customer matching the category, task description, and service address become `UNAVAILABLE` and remain visible in invitation history. Matching ignores letter case and repeated whitespace, and requires matching titles when both are supplied. Other tasks and categories remain available.

Provider job and invitation lists and details return `myProposal` as `null` when the signed-in provider has never submitted a proposal, or as `{id, status}` when they have. Use `GET /providers/me/proposals?page=0&size=20` for that provider's complete proposal history, newest first, including proposals for closed jobs and unavailable invitations.

## Booking lifecycle

Booking list, detail, confirmation, and transition responses include `availableActions`. Use each action's `action` code for the button label and send its `method` and full `path` with the signed-in user's bearer token. After a successful action, replace the displayed booking with the response so the status and buttons update together. An empty array means there is no lifecycle action for that role and status.

| Role | Current status | Action | Target status |
| --- | --- | --- | --- |
| Provider | `CONFIRMED` | `START` | `IN_PROGRESS` |
| Provider | `IN_PROGRESS` | `REPORT_COMPLETE` | `COMPLETION_PENDING` |
| Customer | `COMPLETION_PENDING` | `CONFIRM_COMPLETION` | `COMPLETED` |
| Customer | `CONFIRMED` | `CANCEL` | `CANCELLED` |

The actions use POST and accept an empty body. For `CANCEL`, the client can send `{ "reason": "optional safe text" }`. A cancelled interval becomes discoverable and bookable again. Keep completed and cancelled rows in history views.

List endpoints accept an optional `status` enum filter and retain deterministic newest-confirmed-first pagination. Lifecycle retries already at their target state are safe and do not create duplicate history. Marketplace eligibility changes do not hide existing Bookings, although suspended/deactivated accounts cannot perform lifecycle actions.

Provider cancellation and dispute opening are intentionally absent pending approved policy. Do not synthesize either transition client-side.

Additional stable errors include `POSTING_FEE_NOT_REQUIRED`, `POSTING_FEE_ALREADY_PAID`, `PAYMENT_PROVIDER_UNAVAILABLE`, `PAYMENT_INITIATION_FAILED`, `PAYMENT_VERIFICATION_FAILED`, `PAYMENT_AMOUNT_MISMATCH`, `PAYMENT_CALLBACK_INVALID`, `JOB_NOT_OPEN`, `JOB_NOT_ELIGIBLE`, `INVITATION_NOT_PENDING`, `INVITATION_NOT_OWNED`, `PROPOSAL_ALREADY_EXISTS`, `PROPOSAL_NOT_FOUND`, `PROPOSAL_NOT_PENDING`, and `PROPOSAL_NOT_OWNED`.

## Communication and notifications

Submitting a proposal creates a conversation for the customer and that provider. For a Message button on the proposal, call `POST /me/conversations` with `{"proposalId":"…"}` to open the thread. Existing request- and booking-based calls still work, including reopening the same thread after booking. Use `/me/conversations/{id}/messages` and `/read` for sending, reading, and read receipts. The backend authenticates participants and encrypts message bodies in PostgreSQL with AES-256-GCM. The API returns decrypted messages to participants over HTTPS.

Use `GET /me/notifications` for in-app notifications. Marketplace events include invitation received, accepted, declined, withdrawn, and unavailable; proposal received, rejected, and withdrawn; and booking confirmed, started, completed, and cancelled. Message notifications omit the message text and link to the conversation.

Poll `GET /me/notifications?unreadOnly=true&page=0&size=20`. Mark one with `POST /me/notifications/{id}/read` or all with `/read-all`. Notification text is a safe UI hint; use `relatedEntityType`/`relatedEntityId` to navigate and then fetch the authoritative resource.

Blocking is caller-scoped under `/me/blocks`. Keep historical messages and Booking obligations visible. Disable the composer when `isBlocked` is true or `state` is `CLOSED`. Either participant can close a conversation with `POST /me/conversations/{id}/close`.

On `CONVERSATION_CLOSED`, `USER_BLOCKED`, or `USER_UNBLOCKED` from `/api/v1/me/chat-stream`, reload the conversation identified by `conversationId`. Use the current `isBlocked` value to determine whether either block still applies. Reload metadata on reconnect as well.

For retry, generate a UUID per outgoing message and resend the same `{body, clientMessageId}` after a timeout. Use the returned message ID to reconcile the UI. Read the error `code` from the problem response. For example, `CONTACT_INFO_NOT_ALLOWED` means the message contains contact details that can be shared after booking confirmation.

## Reports, support, and preferences

Submit a report through `POST /me/reports` with a bounded category and, when available, `USER`, `REQUEST`, `BOOKING`, or `CONVERSATION` context. Users can see their own report status; only administrators can moderate.

Create support via `POST /me/support-cases`. A `BOOKING_DISPUTE` requires `bookingId` and can move an eligible Booking to `UNDER_REVIEW`. The frontend must not promise refunds, escrow, payment reversal, or a particular post-resolution Booking transition. Participant case views never include `internalNote`.

Use `GET|PUT /me/preferences` for `preferredLanguage` (`AM` or `EN`) and in-app notification switches. Stable codes/enums are localizable by web/mobile; message bodies, reviews, and other user content are not translated by the backend.

## Feedback and ratings

After a Booking reaches `COMPLETED`, show exactly one submission action to each participant:

- Customer: `POST /customers/me/bookings/{bookingId}/provider-feedback`
- Provider: `POST /providers/me/bookings/{bookingId}/customer-feedback`

Customer ratings describe ease of working with the customer. The customer's own profile and the provider-accessible customer profile return `averageRating` and `reviewCount`. Provider profiles return their service rating, and `GET /providers/{providerId}/reviews` lists visible reviews.

Send `rating` from 1–5 and an optional `comment`. Treat duplicate and non-completed responses as business conflicts; disabling a double tap is useful UX but the backend uniqueness constraint is authoritative. Public reviews come from `GET /providers/{providerId}/reviews` and use a privacy-safe reviewer label. Only visible customer-to-provider feedback affects provider discovery.

Both roles can call `GET /me/reviews?page=0&size=20` to list visible reviews they received. These responses and the feedback submission response include `reviewer.role`, `reviewer.displayName`, and `reviewer.profilePhotoUrl` when available. Load the photo URL with the signed-in user's bearer token and fall back to initials or a placeholder when a name or photo is missing. If either participant has blocked the other, omit reviewer identity in the recipient's view. On `GET /providers/{providerId}/reviews`, send an optional bearer token. Signed-in customers browsing a discoverable provider, the reviewed provider, and each review's author can receive top-level `customerId`, `customerName`, `reviewerName`, and `profilePhotoUrl`, plus the nested `reviewer` object. Both name fields come from `reviewer.displayName`. Send the same bearer token to load the photo. Use `reviewerLabel` if identity details are unavailable, including for anonymous responses.

Use `GET /customers/{customerId}/reviews?page=0&size=20` to list a customer's visible reviews by ID. The customer and providers with a prior marketplace relationship can use this route with a bearer token. A block prevents the provider from opening this list. The customer and the author of an individual review can receive `providerId`, `providerName`, `reviewerName`, and `profilePhotoUrl` alongside the nested `reviewer` object. Both name fields come from `reviewer.displayName`. Load the photo with the same bearer token. Other authorized providers see the `reviewerLabel` only. This route omits booking IDs.

## Amharic input and search

Send English, Amharic, or mixed text in customer and provider names, profiles, skills, service areas, qualifications, portfolios, job and invitation titles and descriptions, addresses, instructions, proposals, chat, reviews, support reports, and cancellation reasons. Preserve the script and wording when saving and displaying the text. Verification evidence `type` accepts Amharic labels. Keep the evidence `identifier` as a stable ASCII key.

| GET route | What `q` searches |
| --- | --- |
| `/categories` | English and Amharic category names and descriptions. A subcategory match retains its parent. |
| `/districts` | District ID and both display names. |
| `/providers` | Public profile name, title, descriptions, skills, pricing, areas, qualifications, portfolio, and assigned category names. |
| `/providers/me/jobs` and `/providers/me/invitations` | Accessible request titles, descriptions, instructions, general areas, and categories. |
| `/customers/me/requests` | The caller's requests, including their own address text. |

Pass `q` as a UTF-8 query parameter of up to 160 characters, for example `q=የቧንቧ ስራ`. Search ignores case and punctuation, including the Ethiopic word separator `፡`, and matches common Amharic spelling variants. Searches apply before pagination and combine with existing filters. Use `serviceArea=ቦሌ` for district coverage, including citywide providers. Search does not translate original profile or job text.

A customer profile may be saved with `serviceAreaId: "bole"` or `serviceAreaName: "ቦሌ"`. The response includes the canonical ID, English `serviceAreaName`, and `serviceAreaNameAm`. District responses include `cityAm`. Display `name.am` and `descriptionAm` for categories in Amharic. Admins can send `descriptionAm` on category create or update. Use the language preference to localize app labels for status codes and dates while continuing to send API enums, numbers, and ISO dates in their usual formats.

## Administrator dashboard and audit

Use `GET /admin/dashboard` for current aggregates and `GET /admin/audit-events?page=0&size=20` for newest-first audit activity; optional `actorId` and `eventType` filters are supported. Account status changes use `POST /admin/accounts/{accountId}/status`. A successful status change invalidates active credentials, so clients must handle subsequent 401 responses normally.

## Advisory AI category suggestion

Call `POST /customers/me/category-suggestions` after the customer enters at least 10 characters of service description. Present the returned active category as a suggestion only. The customer must be able to keep it, choose another category, or continue manually when the API returns `AI_SUGGESTION_INVALID` or `AI_SUGGESTION_UNAVAILABLE`. Do not create the request automatically: the later customer-selected `categoryId` is authoritative.
# Google authentication

Web/mobile obtains a Google **ID token** from the Google client SDK and sends it to `POST /api/v1/auth/google`. The response is the same platform access/refresh pair used by native login. Never use the Google token as `Authorization: Bearer` for platform endpoints. First-time users supply `requestedRole` (`CUSTOMER` or `SERVICE_PROVIDER`); marketplace verification remains `PENDING`. Existing native-email collisions must log in natively and call `POST /api/v1/me/auth-identities/google` to link explicitly.

## Provider CV and certificate updates

Call `PUT /api/v1/providers/me/verification/documents` with the provider bearer token and `multipart/form-data`. Send one `metadata` part with content type `application/json` and repeated `files` parts in the same order as the evidence descriptors.

Metadata example

```json
{"evidence":[{"identifier":"cv","type":"CV"},{"identifier":"certificate-1","type":"CERTIFICATE"}]}
```

Accepted types are `CV`, `CERTIFICATE`, and `QUALIFICATION`. Each supplied type replaces all current files of that type. Send all certificates to retain when replacing certificates. Other evidence and earlier submission versions are retained. Files must be JPEG, PNG, or PDF, at most 5 MiB each, with at most 10 files in the resulting current evidence set. Identifiers must be unique across that set.

The provider must have a reviewed verification attempt. Pending review or an initial unsubmitted verification returns 409. Approved and rejected verification statuses are preserved. Uploaded replacements are provider-supplied attachments and do not represent a new administrative approval. The response uses the existing verification response shape, with the new current submission first. Read it through `GET /api/v1/providers/me/verification`; evidence download links retain their existing owner/admin authorization.
