# Team handoff

## Project

This is the backend for the Skilled Services Booking Platform for Addis Ababa Homes. Website and mobile clients consume one REST API backed by one authoritative PostgreSQL database; clients never connect directly to PostgreSQL.

## Architecture

The application is a Kotlin/Spring Boot modular monolith. Each business package separates transport (`api`), use cases (`application`), domain models/ports (`domain`), and adapters (`infrastructure`). Flyway is the only schema writer and Hibernate runs in validation mode.

## Module ownership

- `identity`: accounts, credentials, roles, account status, JWTs, refresh sessions.
- `profiles`: customer/provider profiles, availability, marketplace verification, evidence, eligibility interfaces.
- `marketplace`: service categories, provider-category associations, approved-provider discovery/comparison.
- `requests`: service requests, protected attachments, Direct Invitations, Posting Fee, provider job feed, proposals and activity events.
- `shared`: ProblemDetail/correlation infrastructure, pagination, time, protected-object storage, notification and interaction-policy ports.
- `booking`: transactional confirmation, authoritative provider-time reservation, participant queries, lifecycle transitions, cancellation, and append-only status history.
- `communication`: conversations/messages, persistent notifications, blocks, reports, support/disputes, account preferences, moderation, and safe audit events.
- `feedback`: reciprocal completed-service feedback, provider rating aggregates/public reviews, and feedback moderation.
- `administration`: dashboard and audit read models; mutations continue through owning module services.
- `integration`: external adapters, currently the optional provider-neutral Spring AI `ChatModel` category suggester.

## Rules contributors must preserve

- Controllers call application services, never JPA repositories.
- A module does not directly mutate another module's owned tables.
- Requests/search use `CustomerEligibilityService` and `ProviderEligibilityService`; they do not query verification persistence.
- Authentication/contact ownership, profile completion and marketplace verification are separate.
- Customer-owned, provider-facing and public DTOs are separate privacy boundaries.
- Exact location/contact data is not exposed to providers before Booking confirmation.
- Payment technology stays behind `PostingFeePaymentGateway`.
- Protected bytes stay behind `ProtectedObjectStorage`; PostgreSQL stores metadata only.
- Add schema through a new Flyway migration; never edit an applied migration.

Architecture rules have executable coverage in `ArchitectureBoundaryTest`.

## Completed milestones

1. Native authentication, JWT/refresh sessions, roles, PostgreSQL/Flyway and deployment foundation.
2. Profiles, availability, onboarding, verification/admin review and marketplace eligibility.
3. Categories, approved-provider discovery/comparison, requests, invitations, drafts and attachments.
4. Verified Posting Fee publication, provider job feed, invitation responses and proposal submission/review/rejection/withdrawal.
4.5. Google ID-token verification, explicit account linking, Google-only accounts, and platform JWT/session issuance.
5. Transactional Proposal acceptance and Booking confirmation with PostgreSQL provider-schedule locking, conflict-aware discovery, post-confirmation privacy, and idempotency.
6. Provider start/completion report, customer completion confirmation, customer pre-service cancellation, schedule release, filtered history, and lifecycle audit records.
7. Relationship-scoped messaging, in-app notifications, blocking/reporting, Booking-linked support/disputes, admin moderation, audit facts, and AM/EN account preferences.
8. Reciprocal completed-Booking feedback, provider rating discovery, admin dashboard/audit/account status operations, and advisory Spring AI category suggestion.

Release hardening added PostgreSQL Booking pagination, batched discovery/job-feed enrichment, deterministic open-job ordering, focused V11 indexes, expanded auth smoke coverage, and final documentation without changing product scope.

## Not implemented

- A real production payment gateway
- Provider-initiated cancellation policy and post-resolution Booking transition
- Provider service payments, escrow, wallets, payouts, and automatic final pricing
- Government/criminal-background checking and autonomous AI decisions

The approved feature scope through Milestone 8 is complete. Subsequent work should be release hardening, production integrations explicitly approved by product, or frontend/mobile integration—not speculative marketplace features.

## Adding a feature

Use this sequence:

1. Domain model and project-owned ports.
2. Application service and transaction boundary.
3. Infrastructure adapter/persistence.
4. API DTO/controller with privacy and role checks.
5. New Flyway migration when schema changes.
6. Unit, PostgreSQL integration, HTTP and concurrency tests proportional to risk.
7. Regenerated OpenAPI and updated frontend/docs.

## Team workflow

`main` is the stable integration branch. This release branch began at `backend-m6-stable`; merge its scoped Milestone 7 and Milestone 8 commits through review, then tag only the verified merge commit. Avoid parallel edits to the same aggregate/service. Suggested ownership areas are Identity/Auth, Profiles/Verification, Marketplace/Discovery/AI boundary, Requests/Payments/Proposals, Booking, Communication/Support, Feedback, and Administration reporting. Merge cross-module interface changes deliberately and keep commits scoped.

Start with [README.md](../README.md), [LOCAL_DEVELOPMENT.md](LOCAL_DEVELOPMENT.md), [AUTHENTICATION.md](AUTHENTICATION.md), and [API_REFERENCE.md](API_REFERENCE.md).

## Verification rollout

The customer and provider API requires the identity document front and a canonical `SELFIE` item with identifier `selfie`. Valid Passport is the only supported document type that omits the back. Government ID, Kebele ID Card, and Renewed Driver's License require it. The web provider flow requires the primary trade certificate, and the API continues to accept provider supporting evidence without it. Confirm a cross-client certificate policy and whether PDF work photos are intended.

Admin decisions require the exact current `submissionId` reviewed, alongside `decision` and `reason`. Update every admin caller before activating the backend. Approval remains manual, and existing eligibility and evidence history continue through Profiles. Flyway V28 adds an upload recovery queue. The upload transaction locks its reservations and clears them on commit. Rolled-back or interrupted uploads remain eligible for reconciliation, which checks committed metadata before deleting bytes. V29 persists the current submission ID. An ambiguous legacy record remains undecidable until the team can establish its current attempt from evidence. V30 keeps uncertain writes in the recovery queue for periodic rechecks. The provider does not document a safe automatic expiration for these records. Monitor rows in `UNCERTAIN` state and retain them until their remote outcome can be established. An older recovery worker can retire those records, so keep it from processing the queue when rolling back the application.

| Combination | Compatibility |
| --- | --- |
| Existing backend and existing web | Existing contract |
| Existing backend and updated web | Partial. The existing validator rejects the license name containing an apostrophe, and the existing admin path does not enforce an attempt precondition. |
| Updated backend and existing web | Uploads fail because the legacy form sends suffixed identifiers without a selfie. |
| Updated backend and updated web | New payload and admin contract. Verify both roles and the admin flow in staging. |
| Updated backend and legacy admin caller | Decisions without `submissionId` return 400. |
| Mobile app versions | Verify actual deployed and replacement versions, including document names, canonical selfie, supporting files, and response identifiers. |

A push to backend `main` can deploy automatically. Keep activation blocked until the team authorizes a coordinated cutover or separately approves a time-limited legacy contract. The current implementation enforces the strict contract.

- Prepare compatible web, mobile, and admin releases before pushing to `main`. Plan how to handle clients with cached browser assets and installed older mobile builds.
- Verify staging uses an ingress cap of at least 51 MiB for both submission paths and check private object storage, protected downloads, and cleanup recovery.
- Smoke-test both roles with real client builds, including passport, two-sided ID, rejection, resubmission, historical evidence, and stale admin decisions.
- Set an approved release window and rollback plan that keeps backend and client contracts compatible. Rehearse application rollback with V30 applied. Older binaries can leave stale current-attempt pointers and remove uncertain recovery records, so suspend KYC submissions and recovery during rollback or first verify a rollback build that preserves both invariants.

See the [verification API contract](API_REFERENCE.md#verification-and-protected-evidence).

## Booking disputes and resolution

`POST /api/v1/admin/support-cases/{caseId}/review` requires an admin bearer token.
Resolving a `BOOKING_DISPUTE` restores the booking's status from immediately
before `UNDER_REVIEW`, with a system history entry attributed to the reviewing
admin and a notification to both participants. A completed service remains
`COMPLETED`; a confirmed booking regains its normal cancellation action.

For a legacy case already `RESOLVED` or `CLOSED` whose booking is stuck, repeat
the same status on this endpoint (for example, `{"status":"CLOSED"}`). Recovery
is idempotent and preserves the existing decision and resolution timestamp.
A newer active dispute prevents recovery through the older case. Deleted-account
bookings remain unavailable. Missing review history returns
`409 BOOKING_REVIEW_HISTORY_INVALID` without guessing a status or closing the case.
Refresh the normal customer/provider booking endpoint after resolution; there is
no new client booking-status endpoint or automatic cancellation.
