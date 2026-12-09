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
