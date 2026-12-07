# Swagger endpoint guide

This is the concise request/response companion to [`openapi.json`](openapi.json). It covers every operation currently exposed in Swagger.

- Local base URL: `http://localhost:8082`
- API prefix: `/api/v1`
- Protected endpoints require `Authorization: Bearer <accessToken>`.
- JSON uses camelCase. UUIDs are strings; dates/times use ISO-8601.
- `?` marks an optional or nullable value.
- `Page<T>` is `{ items: T[], page, size, totalItems, totalPages, hasNext }`.
- Empty input means no request body. Path and query parameters are shown explicitly.

## System, authentication, and account

| Method | Endpoint | Auth | Send | Successful response |
| --- | --- | --- | --- | --- |
| `GET` | `/api/v1/health` | Public | — | `200 HealthResponse` |
| `GET` | `/api/v1/districts` | Public | — | `200 DistrictResponse[]` containing only the 11 Addis Ababa districts |
| `POST` | `/api/v1/auth/register/customers` | Public | `CustomerRegistrationRequest` | `201 AuthResponse` |
| `POST` | `/api/v1/auth/register/service-providers` | Public | `ProviderRegistrationRequest` | `201 AuthResponse` |
| `POST` | `/api/v1/auth/phone/otp` | Public | `RequestPhoneOtpRequest` | `202 PhoneOtpRequestedResponse` |
| `POST` | `/api/v1/auth/phone/otp/verify` | Public | `VerifyPhoneOtpRequest` | `200 PhoneAuthVerifiedResponse` |
| `POST` | `/api/v1/auth/register/phone/customers` | Public | `PhoneVerificationTokenRequest` | `201 AuthResponse` |
| `POST` | `/api/v1/auth/register/phone/service-providers` | Public | `PhoneVerificationTokenRequest` | `201 AuthResponse` |
| `POST` | `/api/v1/auth/login` | Public | `LoginRequest` | `200 AuthResponse` |
| `POST` | `/api/v1/auth/login/phone` | Public | `PhoneVerificationTokenRequest` | `200 AuthResponse` |
| `POST` | `/api/v1/auth/email/verification/resend` | Public | `ResendEmailVerificationRequest` | `202 No Content` |
| `GET` | `/api/v1/auth/email/verify?token=...` | Public | Query: `token` | `200 ContactVerificationResponse` |
| `POST` | `/api/v1/auth/email/verify` | Public | `VerifyEmailRequest` | `200 ContactVerificationResponse` |
| `POST` | `/api/v1/auth/google` | Public | `GoogleAuthRequest` | `200 AuthResponse` |
| `POST` | `/api/v1/auth/refresh` | Public | `RefreshRequest` | `200 AuthResponse` with rotated tokens |
| `POST` | `/api/v1/auth/logout` | Bearer | — | `204 No Content` |
| `GET` | `/api/v1/me` | Bearer | — | `200 AccountResponse` |
| `POST` | `/api/v1/me/auth-identities/google` | Bearer | `GoogleLinkRequest` | `200 ExternalIdentityResponse` |
| `POST` | `/api/v1/me/contact-verification/phone/otp` | Bearer | `{ phone }` matching the account's current E.164 phone | `202 PhoneOtpRequestedResponse` |
| `POST` | `/api/v1/me/contact-verification/phone/otp/verify` | Bearer | `{ challengeId, code }` | `200 ContactVerificationResponse` |

## Service categories

| Method | Endpoint | Auth | Send | Successful response |
| --- | --- | --- | --- | --- |
| `GET` | `/api/v1/categories` | Public | — | `200 CategoryResponse[]` |
| `GET` | `/api/v1/categories/{categoryId}` | Public | Path: `categoryId` | `200 CategoryResponse` |
| `GET` | `/api/v1/admin/categories` | Admin | — | `200 CategoryResponse[]` including inactive categories |
| `POST` | `/api/v1/admin/categories` | Admin | `CreateCategoryRequest` | `200 CategoryResponse` |
| `PATCH` | `/api/v1/admin/categories/{categoryId}` | Admin | Path: `categoryId`; body: `UpdateCategoryRequest` | `200 CategoryResponse` |

## Customer profile, onboarding, and verification

| Method | Endpoint | Auth | Send | Successful response |
| --- | --- | --- | --- | --- |
| `GET` | `/api/v1/customers/me/profile` | Customer | — | `200 CustomerProfileResponse` |
| `PUT` | `/api/v1/customers/me/profile` | Customer | `CustomerProfileRequest` | `200 CustomerProfileResponse` |
| `GET` | `/api/v1/customers/me/onboarding` | Customer | — | `200 CustomerOnboardingStatusResponse` |
| `GET` | `/api/v1/customers/me/verification` | Customer | — | `200 VerificationResponse` |
| `POST` | `/api/v1/customers/me/verification/submissions` | Customer | Multipart: `metadata: VerificationSubmissionRequest`, `files: binary[]`; lists match by position | `200 VerificationResponse` |
| `POST` | `/api/v1/customers/me/category-suggestions` | Customer | `CategorySuggestionRequest` | `200 CategorySuggestionResponse` |

## Profile photos

| Method | Endpoint | Auth | Send | Successful response |
| --- | --- | --- | --- | --- |
| `PUT` | `/api/v1/me/profile-photo` | Customer or Provider | `multipart/form-data`, binary part `file` (`image/jpeg` or `image/png`) | `200 ProfilePhotoResponse` |
| `GET` | `/api/v1/me/profile-photo` | Customer or Provider | — | `200` image bytes with `image/jpeg` or `image/png` |
| `DELETE` | `/api/v1/me/profile-photo` | Customer or Provider | — | `204` |
| `GET` | `/api/v1/providers/{providerId}/profile-photo` | Public, approved provider only | Path: `providerId`; optional response URL query `v` is cache versioning | `200` image bytes with `image/jpeg` or `image/png` |

## Customer service requests, proposals, and posting fees

| Method | Endpoint | Auth | Send | Successful response |
| --- | --- | --- | --- | --- |
| `GET` | `/api/v1/customers/me/requests` | Customer | Query: `page?`, `size?` | `200 Page<CustomerServiceRequestResponse>` |
| `POST` | `/api/v1/customers/me/requests` | Customer | `CreateServiceRequestRequest` | `200 CustomerServiceRequestResponse` |
| `GET` | `/api/v1/customers/me/requests/{requestId}` | Customer | Path: `requestId` | `200 CustomerServiceRequestResponse` |
| `PATCH` | `/api/v1/customers/me/requests/{requestId}` | Customer | Path: `requestId`; body: `UpdateServiceRequestRequest` | `200 CustomerServiceRequestResponse` |
| `POST` | `/api/v1/customers/me/requests/{requestId}/cancel` | Customer | Path: `requestId` | `200 CustomerServiceRequestResponse` |
| `POST` | `/api/v1/customers/me/requests/{requestId}/attachments` | Customer | Path: `requestId`; multipart: `file: binary` | `200 RequestAttachmentResponse` |
| `POST` | `/api/v1/customers/me/requests/{requestId}/request-publication` | Customer | Path: `requestId` | `200 CustomerServiceRequestResponse` |
| `GET` | `/api/v1/customers/me/requests/{requestId}/posting-fee` | Customer | Path: `requestId` | `200 PostingFeeStatusResponse` |
| `POST` | `/api/v1/customers/me/requests/{requestId}/posting-fee/payments` | Customer | Path: `requestId` | `200 PostingFeePaymentResponse` |
| `GET` | `/api/v1/customers/me/requests/{requestId}/proposals` | Customer | Path: `requestId` | `200 CustomerProposalResponse[]` |
| `GET` | `/api/v1/customers/me/proposals/{proposalId}` | Customer | Path: `proposalId` | `200 CustomerProposalResponse` |
| `POST` | `/api/v1/customers/me/proposals/{proposalId}/accept` | Customer | Path: `proposalId`; body: `ConfirmBookingRequest` | `200 CustomerBookingResponse` |
| `POST` | `/api/v1/customers/me/proposals/{proposalId}/reject` | Customer | Path: `proposalId` | `200 ProposalResponse` |

## Customer bookings and feedback

| Method | Endpoint | Auth | Send | Successful response |
| --- | --- | --- | --- | --- |
| `GET` | `/api/v1/customers/me/bookings` | Customer | Query: `status?`, `page?`, `size?` | `200 Page<CustomerBookingResponse>` |
| `GET` | `/api/v1/customers/me/bookings/{bookingId}` | Customer | Path: `bookingId` | `200 CustomerBookingResponse` |
| `POST` | `/api/v1/customers/me/bookings/{bookingId}/cancel` | Customer | Path: `bookingId`; body: `CancelBookingRequest` | `200 CustomerBookingResponse` |
| `POST` | `/api/v1/customers/me/bookings/{bookingId}/confirm-completion` | Customer | Path: `bookingId` | `200 CustomerBookingResponse` |
| `POST` | `/api/v1/customers/me/bookings/{bookingId}/provider-feedback` | Customer | Path: `bookingId`; body: `SubmitFeedbackRequest` | `201 FeedbackResponse` |

## Provider profile, availability, categories, and verification

| Method | Endpoint | Auth | Send | Successful response |
| --- | --- | --- | --- | --- |
| `GET` | `/api/v1/providers/me/profile` | Provider | — | `200 ProviderProfileResponse` |
| `PUT` | `/api/v1/providers/me/profile` | Provider | `ProviderProfileRequest` | `200 ProviderProfileResponse` |
| `GET` | `/api/v1/providers/me/onboarding` | Provider | — | `200 ProviderOnboardingStatusResponse` |
| `GET` | `/api/v1/providers/me/availability` | Provider | — | `200 ProviderAvailabilityResponse` |
| `PUT` | `/api/v1/providers/me/availability` | Provider | `ProviderAvailabilityRequest` | `200 ProviderAvailabilityResponse` |
| `GET` | `/api/v1/providers/me/categories` | Provider | — | `200 CategoryResponse[]` |
| `PUT` | `/api/v1/providers/me/categories` | Provider | `ProviderCategoriesRequest` | `200 CategoryResponse[]` |
| `GET` | `/api/v1/providers/me/verification` | Provider | — | `200 VerificationResponse` |
| `POST` | `/api/v1/providers/me/verification/submissions` | Provider | Multipart: `metadata: VerificationSubmissionRequest`, `files: binary[]`; lists match by position | `200 VerificationResponse` |

## Provider invitations, jobs, proposals, bookings, and feedback

| Method | Endpoint | Auth | Send | Successful response |
| --- | --- | --- | --- | --- |
| `GET` | `/api/v1/providers/me/invitations` | Provider | Query: `page?`, `size?` | `200 Page<ProviderInvitationResponse>` |
| `GET` | `/api/v1/providers/me/invitations/{invitationId}` | Provider | Path: `invitationId` | `200 ProviderInvitationResponse` |
| `POST` | `/api/v1/providers/me/invitations/{invitationId}/accept` | Provider | Path: `invitationId` | `200 InvitationStateResponse` |
| `POST` | `/api/v1/providers/me/invitations/{invitationId}/decline` | Provider | Path: `invitationId` | `200 InvitationStateResponse` |
| `GET` | `/api/v1/providers/me/jobs` | Provider | Query: `page?`, `size?` | `200 Page<ProviderJobResponse>` |
| `GET` | `/api/v1/providers/me/jobs/{requestId}` | Provider | Path: `requestId` | `200 ProviderJobResponse` |
| `POST` | `/api/v1/providers/me/requests/{requestId}/proposals` | Provider | Path: `requestId`; body: `SubmitProposalRequest` | `200 ProposalResponse` |
| `POST` | `/api/v1/providers/me/proposals/{proposalId}/withdraw` | Provider | Path: `proposalId` | `200 ProposalResponse` |
| `GET` | `/api/v1/providers/me/bookings` | Provider | Query: `status?`, `page?`, `size?` | `200 Page<ProviderBookingResponse>` |
| `GET` | `/api/v1/providers/me/bookings/{bookingId}` | Provider | Path: `bookingId` | `200 ProviderBookingResponse` |
| `POST` | `/api/v1/providers/me/bookings/{bookingId}/start` | Provider | Path: `bookingId` | `200 ProviderBookingResponse` |
| `POST` | `/api/v1/providers/me/bookings/{bookingId}/report-complete` | Provider | Path: `bookingId` | `200 ProviderBookingResponse` |
| `POST` | `/api/v1/providers/me/bookings/{bookingId}/customer-feedback` | Provider | Path: `bookingId`; body: `SubmitFeedbackRequest` | `201 FeedbackResponse` |

## Public provider marketplace

| Method | Endpoint | Auth | Send | Successful response |
| --- | --- | --- | --- | --- |
| `GET` | `/api/v1/providers` | Public | Query: `categoryId?`, `serviceArea?`, `available?`, `minExperience?`, `requestedDate?`, `startTime?`, `endTime?`, `pricingText?`, `minRating?`, `sort?`, `page?`, `size?` | `200 Page<PublicProviderResponse>` |
| `GET` | `/api/v1/providers/compare` | Public | Query: `ids` (2–5 provider UUIDs) | `200 PublicProviderResponse[]` |
| `GET` | `/api/v1/providers/{providerId}` | Public | Path: `providerId` | `200 PublicProviderResponse` |
| `GET` | `/api/v1/providers/{providerId}/reviews` | Public | Path: `providerId`; query: `page?`, `size?` | `200 Page<PublicProviderReviewResponse>` |

## Conversations and notifications

| Method | Endpoint | Auth | Send | Successful response |
| --- | --- | --- | --- | --- |
| `GET` | `/api/v1/me/conversations` | Bearer | Query: `page?`, `size?` | `200 Page<ConversationResponse>` |
| `POST` | `/api/v1/me/conversations` | Bearer | `CreateConversationRequest` | `201 ConversationResponse` |
| `GET` | `/api/v1/me/conversations/{conversationId}` | Participant | Path: `conversationId` | `200 ConversationResponse` |
| `POST` | `/api/v1/me/conversations/{conversationId}/close` | Participant | Path: `conversationId` | `200 ConversationResponse` |
| `GET` | `/api/v1/me/conversations/{conversationId}/messages` | Participant | Path: `conversationId`; query: `page?`, `size?` | `200 Page<MessageResponse>` |
| `POST` | `/api/v1/me/conversations/{conversationId}/messages` | Participant | Path: `conversationId`; body: `SendMessageRequest` | `201 MessageResponse` |
| `POST` | `/api/v1/me/conversations/{conversationId}/read` | Participant | Path: `conversationId` | `200 { updatedMessages: integer }` |
| `GET` | `/api/v1/me/notifications` | Bearer | Query: `unreadOnly?`, `page?`, `size?` | `200 Page<NotificationResponse>` |
| `POST` | `/api/v1/me/notifications/{notificationId}/read` | Bearer | Path: `notificationId` | `200 NotificationResponse` |
| `POST` | `/api/v1/me/notifications/read-all` | Bearer | — | `200 { updatedNotifications: integer }` |

## Preferences, blocks, reports, and support

| Method | Endpoint | Auth | Send | Successful response |
| --- | --- | --- | --- | --- |
| `GET` | `/api/v1/me/preferences` | Bearer | — | `200 PreferencesResponse` |
| `PUT` | `/api/v1/me/preferences` | Bearer | `UpdatePreferencesRequest` | `200 PreferencesResponse` |
| `GET` | `/api/v1/me/blocks` | Bearer | — | `200 BlockResponse[]` |
| `POST` | `/api/v1/me/blocks` | Bearer | `CreateBlockRequest` | `201 BlockResponse` |
| `DELETE` | `/api/v1/me/blocks/{blockedAccountId}` | Bearer | Path: `blockedAccountId` | `204 No Content` |
| `GET` | `/api/v1/me/reports` | Bearer | Query: `page?`, `size?` | `200 Page<ReportResponse>` |
| `POST` | `/api/v1/me/reports` | Bearer | `CreateReportRequest` | `201 ReportResponse` |
| `GET` | `/api/v1/me/support-cases` | Bearer | Query: `page?`, `size?` | `200 Page<SupportCaseResponse>` |
| `POST` | `/api/v1/me/support-cases` | Bearer | `CreateSupportCaseRequest` | `201 SupportCaseResponse` |
| `GET` | `/api/v1/me/support-cases/{caseId}` | Owner | Path: `caseId` | `200 SupportCaseResponse` |

## Administration

| Method | Endpoint | Auth | Send | Successful response |
| --- | --- | --- | --- | --- |
| `POST` | `/api/v1/admin/accounts/{accountId}/status` | Admin | Path: `accountId`; body: `ChangeAccountStatusRequest` | `200 AdminAccountResponse` |
| `GET` | `/api/v1/admin/audit-events` | Admin | Query: `actorId?`, `eventType?`, `page?`, `size?` | `200 Page<AdminActivityEvent>` |
| `GET` | `/api/v1/admin/dashboard` | Admin | — | `200 AdminDashboardMetrics` |
| `GET` | `/api/v1/admin/feedback` | Admin | Query: `page?`, `size?` | `200 Page<AdminFeedbackResponse>` |
| `POST` | `/api/v1/admin/feedback/{feedbackId}/moderation` | Admin | Path: `feedbackId`; body: `ModerateFeedbackRequest` | `200 AdminFeedbackResponse` |
| `GET` | `/api/v1/admin/reports` | Admin | Query: `status?`, `page?`, `size?` | `200 Page<ReportResponse>` |
| `POST` | `/api/v1/admin/reports/{reportId}/review` | Admin | Path: `reportId`; body: `ReviewReportRequest` | `200 ReportResponse` |
| `GET` | `/api/v1/admin/support-cases` | Admin | Query: `status?`, `page?`, `size?` | `200 Page<SupportCaseResponse>` |
| `GET` | `/api/v1/admin/support-cases/{caseId}` | Admin | Path: `caseId` | `200 SupportCaseResponse` |
| `POST` | `/api/v1/admin/support-cases/{caseId}/review` | Admin | Path: `caseId`; body: `ReviewSupportCaseRequest` | `200 SupportCaseResponse` |
| `GET` | `/api/v1/admin/verifications` | Admin | Query: `subjectType?`, `status?`, `page?`, `size?` | `200 Page<VerificationSummaryResponse>` |
| `GET` | `/api/v1/admin/verifications/{verificationId}` | Admin | Path: `verificationId` | `200 VerificationResponse` |
| `POST` | `/api/v1/admin/verifications/{verificationId}/decision` | Admin | Path: `verificationId`; body: `VerificationDecisionRequest` | `200 VerificationResponse` |

## Protected downloads and payment callback

| Method | Endpoint | Auth | Send | Successful response |
| --- | --- | --- | --- | --- |
| `GET` | `/api/v1/requests/attachments/{attachmentId}/content` | Authorized customer, invited provider, or admin | Path: `attachmentId` | Binary file stream with stored content type and filename |
| `GET` | `/api/v1/verifications/evidence/{evidenceId}/content` | Evidence owner or admin | Path: `evidenceId` | Binary file stream with stored content type and filename |
| `POST` | `/api/v1/payment-webhooks/{provider}` | Provider-signed callback | Path: `provider`; raw request bytes | `200 PaymentWebhookResponse` |

## Request payload reference

### Identity and profiles

- `CustomerRegistrationRequest`: `{ email, password }`
- `ProviderRegistrationRequest` (Swagger name: `RegistrationRequest`): `{ email, password, phone? }`
- `LoginRequest`: `{ email, password }`
- `RefreshRequest`: `{ refreshToken }`
- `GoogleAuthRequest`: `{ idToken, requestedRole?, phone? }`
- `GoogleLinkRequest`: `{ idToken }`
- `CustomerProfileRequest`: `{ fullName, email, phone?, preferredLanguage, serviceAreaId }`. New selections must come from `GET /api/v1/districts`; the former `bole-medhanialem` value is canonicalized to `bole`, and an existing stored legacy ID may be retained during unrelated edits. `email` must match the authenticated account; a changed phone becomes unverified.
- `ProviderProfileRequest`: `{ fullName?, email?, phone?, professionalDescription, skills[], experienceYears, serviceArea, pricingSummary, portfolioSummary? }`. Older payloads remain valid; changing email/phone clears that contact's verification.
- `ProviderAvailabilityRequest`: `{ available, ranges[] }`, where each range is `{ dayOfWeek, startTime, endTime }`.
- `ProviderCategoriesRequest`: `{ categoryIds[] }`

### Requests, proposals, bookings, and verification

- `CreateServiceRequestRequest`: `{ type, providerId?, categoryId, description, generalArea, exactLocation?, locationUrl?, preferredDate, preferredStartTime?, preferredEndTime?, budgetMin?, budgetMax?, urgency?, specialInstructions? }`. Supply an address or an HTTPS Google Maps link.
- `UpdateServiceRequestRequest`: `{ description?, generalArea?, exactLocation?, locationUrl?, preferredDate?, preferredStartTime?, preferredEndTime?, budgetMin?, budgetMax?, urgency?, specialInstructions? }`
- `SubmitProposalRequest`: `{ proposedPrice, expectedTimeline, providerMessage, conditions? }`
- `ConfirmBookingRequest`: `{ scheduledStart, scheduledEnd? }`. The default reservation is one hour.
- `CancelBookingRequest`: `{ reason? }`
- `SubmitFeedbackRequest`: `{ rating, comment? }`, with `rating` from 1 to 5.
- `VerificationSubmissionRequest` takes an `evidence` array of `{ identifier, type }`. Send exactly one JSON metadata part and the corresponding repeated binary files in the same order. See [verification and protected evidence](API_REFERENCE.md#verification-and-protected-evidence) for document types, required evidence, and limits.
- `VerificationResponse` includes nullable `rejectionReason` and retains `decisionReason` and `reviewedAt`. `VerificationDecisionRequest` requires `decision`, `reason`, and the reviewed `submissionId`.
- `CategorySuggestionRequest`: `{ description }`

### Communication and moderation

- `CreateConversationRequest`: `{ requestId?, bookingId?, proposalId?, counterpartAccountId? }`. Supply exactly one context ID. When needed, `counterpartAccountId` identifies the other participant in a request.
- `SendMessageRequest`: `{ body, clientMessageId? }`. Reuse the same UUID and body when retrying a send.
- `UpdatePreferencesRequest`: `{ preferredLanguage, marketplaceNotificationsEnabled, communicationNotificationsEnabled, supportNotificationsEnabled }`
- `CreateBlockRequest`: `{ blockedAccountId, reasonCategory? }`
- `CreateReportRequest`: `{ reportedAccountId, relatedEntityType?, relatedEntityId?, category, description }`
- `ReviewReportRequest`: `{ status, moderationNote? }`
- `CreateSupportCaseRequest`: `{ bookingId?, requestId?, type, description }`
- `ReviewSupportCaseRequest`: `{ status, internalNote?, resolutionOutcome? }`

### Administration

- `ChangeAccountStatusRequest`: `{ status }`
- `CreateCategoryRequest`: `{ parentId?, nameEn, nameAm, description?, active }`
- `UpdateCategoryRequest`: `{ nameEn?, nameAm?, description?, active? }`
- `ModerateFeedbackRequest`: `{ visible, reason? }`
- `VerificationDecisionRequest`: `{ decision, reason }`, where `decision` is `APPROVED` or `REJECTED`.

## Response payload reference

### Identity, profile, and onboarding

- `HealthResponse`: `{ status }`
- `AuthResponse`: `{ tokenType, accessToken, accessTokenExpiresAt, refreshToken, refreshTokenExpiresAt, user: AccountResponse }`
- `AccountResponse`: `{ id, email?, phone?, status, roles[], contactVerification, marketplaceVerifications[], createdAt, updatedAt }`; phone-only accounts omit `email` because null JSON properties are omitted.
- `ExternalIdentityResponse`: `{ provider, verifiedEmail, linkedAt }`
- `CustomerProfileResponse`: `{ accountId, fullName, email, emailVerified, phone?, phoneVerified, serviceAreaId, serviceAreaName, preferredLanguage, profilePhotoUrl?, setupComplete, createdAt, updatedAt }`
- `DistrictResponse`: `{ id, name, city }`, where `city` is always `Addis Ababa`.
- `CustomerOnboardingStatusResponse`: `{ role, accountStatus, setupStatus, setupComplete, marketplaceEligible, contactVerification, requirements, verificationStatus, verificationSubmittedAt? }`
- `ProviderProfileResponse`: `{ accountId, fullName?, email, emailVerified, phone?, phoneVerified, professionalDescription, skills[], experienceYears, serviceArea, pricingSummary, portfolioSummary?, profilePhotoAvailable, profilePhotoUrl?, setupComplete, createdAt, updatedAt }` (private authenticated endpoint only).
- `ProfilePhotoResponse`: `{ profilePhotoUrl }`; the URL is an API delivery route, never a Supabase bucket/object URL.
- `ProviderOnboardingStatusResponse`: `{ accountStatus, role, setupStatus, setupComplete, verificationStatus, verificationSubmittedAt?, marketplaceEligible, contactVerification, requirements }`
- `PhoneOtpRequestedResponse`: `{ challengeId, expiresAt, resendAvailableAt }`; it never contains the OTP.
- `ContactVerificationResponse`: `{ emailVerified, phoneVerified }`.
- `ProviderAvailabilityResponse`: `{ available, ranges[], updatedAt? }`; each range is `{ id, dayOfWeek, startTime, endTime }`.

### Categories and marketplace

- `CategoryResponse`: `{ id, parentId?, name: { en, am }, description?, active, subcategories[], createdAt, updatedAt }`
- `CategorySuggestionResponse`: `{ suggestedCategoryId, name: { en, am }, confidence?, explanation?, advisory }`
- `PublicProviderResponse`: `{ providerId, professionalDescription, skills[], experienceYears, serviceArea, pricingSummary, portfolioSummary?, profilePhotoAvailable, profilePhotoUrl?, available, availability[], categories[], verificationApproved, averageRating?, ratingCount, profileUpdatedAt }`
- `PublicProviderReviewResponse`: `{ id, rating, comment?, reviewerLabel, createdAt }`

### Service requests and payments

- `CustomerServiceRequestResponse`: `{ id, type, status, providerId?, invitationStatus?, categoryId, description, generalArea, exactLocation, preferredDate, preferredStartTime?, preferredEndTime?, budgetMin?, budgetMax?, urgency?, specialInstructions?, postingFeeRequired, published, attachments[], createdAt, updatedAt, cancelledAt? }`
- `ProviderInvitationResponse`: `{ invitationId, invitationStatus, requestId, categoryId, description, generalArea, preferredDate, preferredStartTime?, preferredEndTime?, budgetMin?, budgetMax?, urgency?, specialInstructions?, attachments[], createdAt }`
- `InvitationStateResponse`: `{ invitationId, requestId, status, updatedAt }`
- `ProviderJobResponse`: `{ requestId, categoryId, description, generalArea, preferredDate, preferredStartTime?, preferredEndTime?, budgetMin?, budgetMax?, urgency?, specialInstructions?, attachments[], publishedAt }`
- `RequestAttachmentResponse`: `{ id, originalFilename, contentType, sizeBytes, downloadPath, uploadedAt }`
- `PostingFeeStatusResponse`: `{ requestId, paymentRequired, amount, currency, paymentId?, transactionStatus?, published }`
- `PostingFeePaymentResponse`: `{ paymentId, requestId, provider, status, amount, currency, nextAction, createdAt, verifiedAt?, published }`
- `PaymentWebhookResponse`: `{ paymentId, status, published }`

### Proposals, bookings, and feedback

- `ProposalResponse`: `{ id, requestId, providerId, proposedPrice, expectedTimeline, providerMessage, conditions?, status, createdAt, updatedAt, withdrawnAt?, rejectedAt? }`
- `CustomerProposalResponse`: `{ proposal: ProposalResponse, provider: { providerId, professionalDescription, skills[], experienceYears, serviceArea, pricingSummary, profilePhotoAvailable } }`
- `CustomerBookingResponse`: `{ id, requestId, proposalId, providerId, agreedPrice, currency, scheduledStart, scheduledEnd, status, description, generalArea, exactLocation, confirmedAt, startedAt?, providerReportedCompleteAt?, completedAt?, cancelledAt?, cancellationReason?, statusHistory[] }`
- `ProviderBookingResponse`: customer booking fields plus `{ customerId, customerPhone? }` instead of `providerId`.
- `FeedbackResponse`: `{ id, bookingId, direction, rating, comment?, visible, createdAt }`

### Verification

- `VerificationResponse`: `{ id, subjectUserId, subjectType, status, submittedAt?, reviewedAt?, reviewerAdminId?, decisionReason?, createdAt, updatedAt, submissions[], decisions[] }`
- `VerificationSummaryResponse`: `{ id, subjectUserId, subjectType, status, submittedAt?, updatedAt }`
- A verification submission contains `{ id, submittedAt, evidence[] }`; evidence contains `{ id, identifier, type, originalFilename, contentType, sizeBytes, downloadPath, uploadedAt }`.

### Communication, reports, and support

- `ConversationResponse`: `{ id, requestId?, bookingId?, customerId, providerId, state, createdAt, lastActivityAt, isBlocked }`
- `MessageResponse`: `{ id, conversationId, senderAccountId, body, sentAt, readAt? }`
- `NotificationResponse`: `{ id, type, title, message, relatedEntityType?, relatedEntityId?, createdAt, readAt? }`
- `PreferencesResponse`: `{ preferredLanguage, marketplaceNotificationsEnabled, communicationNotificationsEnabled, supportNotificationsEnabled, updatedAt? }`
- `BlockResponse`: `{ blockedAccountId, reasonCategory?, createdAt }`
- `ReportResponse`: `{ id, reporterAccountId, reportedAccountId, relatedEntityType?, relatedEntityId?, category, description, status, createdAt, reviewedAt?, moderationNote? }`
- `SupportCaseResponse`: `{ id, creatorAccountId, bookingId?, requestId?, type, description, status, createdAt, updatedAt, assignedAdminId?, internalNote?, resolutionOutcome?, resolvedAt? }`. `internalNote` is visible only to administrators.

### Administration

- `AdminAccountResponse`: `{ id, roles[], status, updatedAt }`
- `AdminActivityEvent`: audit event fields for actor, event type, entity, metadata, and timestamp.
- `AdminDashboardMetrics`: customer/provider totals, category count, request/booking/payment/verification counts, completed/cancelled totals, average rating, open reports/support cases, and recent activity.
- `AdminFeedbackResponse`: `{ id, bookingId, raterAccountId, rateeAccountId, direction, rating, comment?, visible, createdAt, moderatedBy?, moderatedAt?, moderationReason? }`

## Error responses

Errors use `application/problem+json`:

```json
{
  "status": 400,
  "title": "Bad Request",
  "detail": "Human-readable explanation",
  "instance": "/api/v1/example",
  "code": "stable.machine_readable_code",
  "requestId": "correlation-id"
}
```

Common statuses are `400` invalid input, `401` missing/invalid authentication, `403` insufficient role or ownership, `404` missing resource, `409` duplicate or invalid state transition, `413` upload too large, `415` unsupported upload type, and `503` unavailable optional integration.
