# Admin account directory

GET /api/v1/admin/accounts and GET /api/v1/admin/accounts/{accountId} require an active administrator. The application service also verifies administrator access. Existing account status and verification decision contracts remain unchanged.

## List

Optional parameters: search (maximum 200 characters), role (CUSTOMER, SERVICE_PROVIDER, ADMIN), status (ACTIVE, SUSPENDED, DEACTIVATED), verificationType (CUSTOMER, PROVIDER), verificationStatus (NOT_SUBMITTED, PENDING, APPROVED, REJECTED), page (zero-based, default 0), size (1–100, default 20).

Search is case-insensitive literal substring matching on profile names, email and phone, or an exact UUID match. Percent and underscore characters are literal, not SQL wildcards. Roles mean registered roles; marketplaceMode is returned separately. Filters are combined with AND. Verification type and status match the same verification record. PENDING requires an actual submission. NOT_SUBMITTED includes missing records and unsubmitted records; a type-specific NOT_SUBMITTED filter requires that registered role or an existing verification of that type. With no type, NOT_SUBMITTED means no verification records or at least one unsubmitted record.

The standard PageResponse envelope contains items, page, size, totalItems, totalPages and hasNext. Accounts appear once, ordered by createdAt descending then id descending. Profile-less and real deactivated accounts remain visible. Credential-free history_only placeholders created by account deletion are excluded from list and detail.

Each row contains id, fullName, email, phone, status, roles, marketplaceMode, emailVerified, phoneVerified, createdAt, updatedAt and verifications. Names prefer a nonblank provider name, then a nonblank customer name. Each verification summary contains id, type, status, submittedAt and reviewedAt. Both customer/provider summaries are retained.

## Detail

The response has account (the list summary), dateOfBirth, gender, nullable customerProfile and nullable providerProfile. Profile DTOs expose administrative contact-area, professional, qualification and portfolio information. They never include object keys, password hashes, credentials, token material or credential versions. Verification evidence/history is loaded separately using existing protected admin verification endpoints linked by verification ID.

Missing accounts return the existing identity.account_not_found error. Invalid parameters use existing request validation errors. Unauthenticated and non-admin callers receive 401 and 403 respectively. Missing profile and verification records are normal, not errors.

The frontend preserves list search/filter/page parameters in account navigation and links back from verification evidence to the originating account. Status changes continue to revoke sessions, audit changes and reject self-status changes. The frontend offers suspend/reactivate; it does not add account deletion or contact editing.

V37 adds a partial index for stable directory ordering. No configuration changes are required. Offset pagination can move between requests as new accounts are created; list count and rows use a repeatable-read transaction for each response.

## Granting and revoking administrator access

`PUT /api/v1/admin/accounts/{accountId}/admin-access` requires an active administrator's native Lenny bearer token.
Send `{"enabled":true}` to promote an existing active account with a verified email or phone; send `{"enabled":false}` to demote another administrator.
All administrators, including newly promoted ones, have the same authority to manage admin access. Public registration cannot grant this role.
Find the target UUID using the existing protected `GET /api/v1/admin/accounts?search=<email-or-name>` directory first.

The response contains `id`, `adminAccess`, `roles`, nullable `marketplaceMode`, `reauthenticationRequired`, and `updatedAt`.
On a change, all target refresh sessions are revoked and the account credential version is incremented, invalidating existing access tokens and OAuth login sessions.
The target must sign in again; this endpoint never issues tokens or changes passwords.
Repeated requests for the current setting return `reauthenticationRequired:false` without revoking sessions or duplicating audit events.

Promotion adds `ADMIN` while preserving existing customer/provider roles, profile data, verification records and booking history.
It clears the provider browsing mode so that it cannot hide administrator access.
Demotion removes only `ADMIN`. An account that previously had only `ADMIN` becomes `CUSTOMER`; an existing provider keeps its provider role and can use the existing marketplace switch afterwards.
Existing onboarding requirements still apply when a demoted admin has no customer profile; verified status is never fabricated.

For a handover:

1. Sign in as the original administrator and promote the intended successor with `{"enabled":true}`.
2. In a separate browser session or API client, sign in afresh as the successor and confirm access to the admin account directory.
3. Using the successor's token, demote the original administrator with `{"enabled":false}`.
4. The original account signs in again and receives its remaining customer/provider roles (or `CUSTOMER` for an admin-only account).

Self-demotion returns `409 identity.admin_access_change_invalid`; inactive or unverified promotion targets return the same code.
Unknown and deleted history-only targets return `404 identity.account_not_found`; missing/null `enabled` returns `400`.
The existing status endpoint also rejects self-status changes.
Both status and role mutations share a PostgreSQL transaction-scoped advisory lock, recheck the actor after acquiring it, and enforce at least one active administrator.
Consequently simultaneous reciprocal demotion/suspension requests cannot remove every active admin; the request whose actor has just lost access is refused.
The invariant also returns `409 identity.last_active_admin` if a mutation would remove the last active administrator.

`ADMIN_ACCESS_GRANTED` and `ADMIN_ACCESS_REVOKED` audit events record acting admin and target UUID and are available through the existing audit-events endpoint.
There are no new tables, migrations, secrets, or deployment variables. No frontend changes are included.
