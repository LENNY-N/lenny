package com.skilledservices.platform.identity.domain

open class IdentityException(
    message: String,
    val code: String,
) : RuntimeException(message)

class DuplicateContactException(field: String) :
    IdentityException("An account already uses this $field", "identity.contact_already_registered")

class InvalidCredentialsException :
    IdentityException("The supplied credentials are invalid", "identity.invalid_credentials")

class InvalidRefreshTokenException :
    IdentityException("The refresh session is invalid or expired", "identity.invalid_refresh_token")

class InactiveAccountException :
    IdentityException("The account is not active", "identity.account_inactive")

class AccountNotFoundException :
    IdentityException("The authenticated account no longer exists", "identity.account_not_found")

class AccountStatusChangeInvalidException(message: String) :
    IdentityException(message, "identity.account_status_change_invalid")

class AdminAccessChangeInvalidException(message: String) :
    IdentityException(message, "identity.admin_access_change_invalid")

class LastActiveAdminException : IdentityException(
    "At least one active administrator must remain", "identity.last_active_admin",
)

class ContactEmailMismatchException :
    IdentityException(
        "Profile email must match the authenticated account; use the verified email-change flow to change it",
        "identity.contact_email_mismatch",
    )

class GoogleAuthUnavailableException : IdentityException("Google authentication is not configured", "identity.google_auth_unavailable")
class GoogleTokenInvalidException : IdentityException("The Google ID token is invalid", "identity.google_token_invalid")
class GoogleTokenExpiredException : IdentityException("The Google ID token is expired", "identity.google_token_expired")
class GoogleAudienceInvalidException : IdentityException("The Google ID token audience is not allowed", "identity.google_audience_invalid")
class GoogleEmailNotVerifiedException : IdentityException("Google has not verified this email", "identity.google_email_not_verified")
class GoogleAccountLinkRequiredException : IdentityException("Authenticate to the existing account and explicitly link Google", "identity.google_account_link_required")
class GoogleIdentityAlreadyLinkedException : IdentityException("This Google identity or account is already linked", "identity.google_identity_already_linked")
class GoogleRegistrationRoleRequiredException : IdentityException("A CUSTOMER or SERVICE_PROVIDER role is required for first-time Google registration", "identity.google_registration_role_required")
class GoogleIdentityEmailMismatchException : IdentityException("Google verified email must match the platform account email", "identity.google_identity_email_mismatch")

class AccountDeletionForbiddenException : IdentityException(
    "Only active customer and service provider accounts can use self-service deletion",
    "identity.account_deletion_forbidden",
)

class MarketplaceModeForbiddenException : IdentityException(
    "Only accounts registered as providers can switch marketplace modes",
    "identity.marketplace_mode_forbidden",
)

class MarketplaceModeInvalidException : IdentityException(
    "Choose CUSTOMER or SERVICE_PROVIDER",
    "identity.marketplace_mode_invalid",
)

class MarketplaceModeSessionExpiredException : IdentityException(
    "Sign in again using the current marketplace mode",
    "identity.marketplace_mode_session_expired",
)

class MarketplaceModeContactReadOnlyException : IdentityException(
    "Switch to provider mode to change shared account contact details",
    "identity.marketplace_mode_contact_read_only",
)
