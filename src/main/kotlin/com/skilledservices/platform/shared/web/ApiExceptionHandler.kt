package com.skilledservices.platform.shared.web

import com.skilledservices.platform.identity.domain.DuplicateContactException
import com.skilledservices.platform.identity.domain.IdentityException
import com.skilledservices.platform.identity.domain.InactiveAccountException
import com.skilledservices.platform.identity.domain.InvalidCredentialsException
import com.skilledservices.platform.identity.domain.InvalidRefreshTokenException
import com.skilledservices.platform.identity.domain.*
import jakarta.servlet.http.HttpServletRequest
import com.skilledservices.platform.profiles.domain.ForbiddenVerificationAccessException
import com.skilledservices.platform.profiles.domain.InvalidVerificationTransitionException
import com.skilledservices.platform.profiles.domain.ProfileNotFoundException
import com.skilledservices.platform.profiles.domain.ProfilePhotoNotFoundException
import com.skilledservices.platform.profiles.domain.ProfilePhotoTooLargeException
import com.skilledservices.platform.profiles.domain.ProfilePhotoUnsupportedTypeException
import com.skilledservices.platform.profiles.domain.ProfileRoleRequiredException
import com.skilledservices.platform.profiles.domain.ProfilesException
import com.skilledservices.platform.profiles.domain.UnsupportedUploadTypeException
import com.skilledservices.platform.profiles.domain.UploadTooLargeException
import com.skilledservices.platform.profiles.domain.VerificationAlreadyPendingException
import com.skilledservices.platform.profiles.domain.VerificationNotFoundException
import com.skilledservices.platform.marketplace.domain.CategoryDuplicateException
import com.skilledservices.platform.marketplace.domain.CategoryNotFoundException
import com.skilledservices.platform.marketplace.domain.MarketplaceException
import com.skilledservices.platform.marketplace.domain.ProviderNotPublicException
import com.skilledservices.platform.marketplace.domain.AiSuggestionUnavailableException
import com.skilledservices.platform.requests.domain.*
import com.skilledservices.platform.booking.domain.*
import com.skilledservices.platform.communication.domain.*
import com.skilledservices.platform.feedback.domain.*
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.method.annotation.HandlerMethodValidationException
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.multipart.MaxUploadSizeExceededException
import org.springframework.web.multipart.MultipartException
import org.springframework.web.multipart.support.MissingServletRequestPartException
import com.skilledservices.platform.shared.storage.ProtectedStorageUnavailableException
import java.net.URI
import org.slf4j.LoggerFactory
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.AuthenticationException
import org.springframework.web.ErrorResponse
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.bind.MissingServletRequestParameterException
import jakarta.validation.ConstraintViolationException

@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class ApiExceptionHandler {
    private val logger = LoggerFactory.getLogger(javaClass)

    @ExceptionHandler(MethodArgumentTypeMismatchException::class, MissingServletRequestParameterException::class, ConstraintViolationException::class)
    fun invalidParameters(request: HttpServletRequest): ResponseEntity<ProblemDetail> =
        problem(HttpStatus.BAD_REQUEST, "request.validation_failed", "One or more request parameters are invalid", request)

    @ExceptionHandler(Exception::class)
    fun unexpected(exception: Exception, request: HttpServletRequest): ResponseEntity<ProblemDetail> {
        // Let Spring Security distinguish anonymous 401s from authenticated 403s.
        if (exception is AccessDeniedException || exception is AuthenticationException) throw exception
        if (exception is ErrorResponse) {
            val status = HttpStatus.resolve(exception.statusCode.value()) ?: HttpStatus.INTERNAL_SERVER_ERROR
            return problem(status, "request.invalid", "The request could not be processed", request)
                .let { ResponseEntity.status(status).headers(exception.headers).body(it.body) }
        }
        logger.error("Unhandled backend failure type={} requestId={}", exception.javaClass.name, request.getAttribute(CORRELATION_ID_ATTRIBUTE))
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "server.unavailable", "The server could not complete the request. Please try again shortly.", request)
    }

    @ExceptionHandler(ProtectedStorageUnavailableException::class)
    fun protectedStorageUnavailable(request: HttpServletRequest): ResponseEntity<ProblemDetail> = problem(
        HttpStatus.SERVICE_UNAVAILABLE,
        "PROTECTED_STORAGE_UNAVAILABLE",
        "Protected file storage is temporarily unavailable",
        request,
    )

    @ExceptionHandler(HandlerMethodValidationException::class)
    fun methodValidation(
        exception: HandlerMethodValidationException,
        request: HttpServletRequest,
    ): ResponseEntity<ProblemDetail> = problem(
        status = HttpStatus.BAD_REQUEST,
        code = "request.validation_failed",
        detail = "One or more request fields are invalid",
        request = request,
    )

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun unreadableBody(request: HttpServletRequest): ResponseEntity<ProblemDetail> = problem(
        status = HttpStatus.BAD_REQUEST,
        code = "request.invalid_body",
        detail = "The request body is missing or malformed",
        request = request,
    )

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun validation(
        exception: MethodArgumentNotValidException,
        request: HttpServletRequest,
    ): ResponseEntity<ProblemDetail> {
        val errors = exception.bindingResult.fieldErrors
            .groupBy({ it.field }, { it.defaultMessage ?: "is invalid" })
        return problem(
            status = HttpStatus.BAD_REQUEST,
            code = "request.validation_failed",
            detail = "One or more request fields are invalid",
            request = request,
            extra = mapOf("errors" to errors),
        )
    }

    @ExceptionHandler(IdentityException::class)
    fun identity(exception: IdentityException, request: HttpServletRequest): ResponseEntity<ProblemDetail> {
        val status = when (exception) {
            is AdminAccessChangeInvalidException, is LastActiveAdminException -> HttpStatus.CONFLICT
            is DuplicateContactException -> HttpStatus.CONFLICT
            is AccountDeletionForbiddenException, is MarketplaceModeForbiddenException,
            is MarketplaceModeContactReadOnlyException -> HttpStatus.FORBIDDEN
            is GoogleAuthUnavailableException -> HttpStatus.SERVICE_UNAVAILABLE
            is EmailVerificationDeliveryUnavailableException -> HttpStatus.BAD_GATEWAY
            is EmailVerificationRateLimitException, is PasswordOtpBusyException -> HttpStatus.TOO_MANY_REQUESTS
            is EmailVerificationExpiredException -> HttpStatus.GONE
            is EmailVerificationUsedException -> HttpStatus.CONFLICT
            is GoogleAccountLinkRequiredException, is GoogleIdentityAlreadyLinkedException -> HttpStatus.CONFLICT
            is GoogleRegistrationRoleRequiredException, is GoogleIdentityEmailMismatchException,
            is AccountStatusChangeInvalidException, is ContactEmailMismatchException,
            is MarketplaceModeInvalidException -> HttpStatus.BAD_REQUEST
            is GoogleTokenInvalidException, is GoogleTokenExpiredException, is GoogleAudienceInvalidException,
            is GoogleEmailNotVerifiedException -> HttpStatus.UNAUTHORIZED
            is InvalidCredentialsException, is InvalidRefreshTokenException, is InactiveAccountException,
            is EmailNotVerifiedException, is MarketplaceModeSessionExpiredException -> HttpStatus.UNAUTHORIZED
            is EmailVerificationInvalidException, is PasswordOtpInvalidException, is PasswordOtpInputException,
            is PasswordPolicyException -> HttpStatus.BAD_REQUEST
            else -> HttpStatus.NOT_FOUND
        }
        return problem(status, exception.code, exception.message ?: status.reasonPhrase, request)
    }

    @ExceptionHandler(PhoneOtpException::class)
    fun phoneOtp(exception: PhoneOtpException, request: HttpServletRequest): ResponseEntity<ProblemDetail> {
        val status = when (exception) {
            is PhoneOtpRateLimitException, is PhoneOtpCooldownException, is PhoneOtpAttemptLimitException -> HttpStatus.TOO_MANY_REQUESTS
            is PhoneOtpGatewayUnavailableException -> HttpStatus.BAD_GATEWAY
            is PhoneOtpForbiddenException -> HttpStatus.FORBIDDEN
            is PhoneOtpNotFoundException -> HttpStatus.NOT_FOUND
            is PhoneOtpUsedException, is PhoneAuthTokenUsedException -> HttpStatus.CONFLICT
            is PhoneOtpExpiredException, is PhoneAuthTokenExpiredException -> HttpStatus.GONE
            else -> HttpStatus.BAD_REQUEST
        }
        return problem(status, exception.otpCode, exception.message ?: status.reasonPhrase, request)
    }

    @ExceptionHandler(DataIntegrityViolationException::class)
    fun constraintViolation(request: HttpServletRequest): ResponseEntity<ProblemDetail> =
        problem(
            HttpStatus.CONFLICT,
            "request.conflict",
            "The request conflicts with existing data",
            request,
        )

    @ExceptionHandler(ProfilesException::class)
    fun profiles(exception: ProfilesException, request: HttpServletRequest): ResponseEntity<ProblemDetail> {
        val status = when (exception) {
            is ProfileNotFoundException, is ProfilePhotoNotFoundException, is VerificationNotFoundException -> HttpStatus.NOT_FOUND
            is ForbiddenVerificationAccessException, is ProfileRoleRequiredException -> HttpStatus.FORBIDDEN
            is VerificationAlreadyPendingException, is InvalidVerificationTransitionException -> HttpStatus.CONFLICT
            is UnsupportedUploadTypeException, is ProfilePhotoUnsupportedTypeException -> HttpStatus.UNSUPPORTED_MEDIA_TYPE
            is UploadTooLargeException, is ProfilePhotoTooLargeException -> HttpStatus.PAYLOAD_TOO_LARGE
            else -> HttpStatus.BAD_REQUEST
        }
        return problem(status, exception.code, exception.message ?: status.reasonPhrase, request)
    }

    @ExceptionHandler(MarketplaceException::class)
    fun marketplace(exception: MarketplaceException, request: HttpServletRequest): ResponseEntity<ProblemDetail> {
        val status = when (exception) {
            is CategoryNotFoundException, is ProviderNotPublicException -> HttpStatus.NOT_FOUND
            is CategoryDuplicateException -> HttpStatus.CONFLICT
            is AiSuggestionUnavailableException -> HttpStatus.SERVICE_UNAVAILABLE
            else -> HttpStatus.BAD_REQUEST
        }
        return problem(status, exception.code, exception.message ?: status.reasonPhrase, request)
    }

    @ExceptionHandler(RequestsException::class)
    fun requests(exception: RequestsException, request: HttpServletRequest): ResponseEntity<ProblemDetail> {
        val status = when (exception) {
            is RequestNotFoundException, is InvitationNotFoundException, is ProposalNotFoundException, is JobNotOpenException -> HttpStatus.NOT_FOUND
            is RequestNotOwnedException, is AttachmentAccessDeniedException, is CustomerNotEligibleException,
            is InvitationNotOwnedException, is ProposalNotOwnedException, is JobNotEligibleException -> HttpStatus.FORBIDDEN
            is ProviderNotEligibleException, is InvalidRequestStateException, is PostingFeeAlreadyPaidException,
            is InvitationNotPendingException, is ProposalAlreadyExistsException, is ProposalNotPendingException -> HttpStatus.CONFLICT
            is InvalidCbePaymentDetailsException -> HttpStatus.BAD_REQUEST
            is CbePaymentSubmissionLimitException -> HttpStatus.TOO_MANY_REQUESTS
            is PaymentProviderUnavailableException -> HttpStatus.SERVICE_UNAVAILABLE
            is PaymentInitiationFailedException -> HttpStatus.BAD_GATEWAY
            is PaymentCallbackInvalidException -> HttpStatus.UNAUTHORIZED
            is UnsupportedRequestAttachmentTypeException -> HttpStatus.UNSUPPORTED_MEDIA_TYPE
            is RequestAttachmentTooLargeException -> HttpStatus.PAYLOAD_TOO_LARGE
            else -> HttpStatus.BAD_REQUEST
        }
        return problem(status, exception.code, exception.message ?: status.reasonPhrase, request)
    }

    @ExceptionHandler(BookingException::class)
    fun booking(exception: BookingException, request: HttpServletRequest): ResponseEntity<ProblemDetail> {
        val status = when (exception) {
            is BookingNotFoundException, is BookingRescheduleNotFoundException -> HttpStatus.NOT_FOUND
            is BookingUnavailableException -> HttpStatus.GONE
            is BookingNotOwnedException, is BookingActorInactiveException -> HttpStatus.FORBIDDEN
            is BookingScheduleInvalidException, is BookingRecurrenceInvalidException, is BookingCancellationReasonInvalidException,
            is BookingRescheduleInputException -> HttpStatus.BAD_REQUEST
            is ProviderNotAvailableException, is BookingScheduleConflictException,
            is RequestAlreadyHasBookingException, is ProposalNotAcceptableException,
            is BookingInvalidTransitionException, is BookingRescheduleConflictException, is BookingReviewHistoryInvalidException -> HttpStatus.CONFLICT
            else -> HttpStatus.BAD_REQUEST
        }
        return problem(status, exception.code, exception.message ?: status.reasonPhrase, request)
    }

    @ExceptionHandler(CommunicationException::class)
    fun communication(exception: CommunicationException, request: HttpServletRequest): ResponseEntity<ProblemDetail> {
        val status = when (exception) {
            is SelfInteractionException -> HttpStatus.FORBIDDEN
            is ConversationNotFoundException, is ReportNotFoundException, is SupportCaseNotFoundException,
            is NotificationNotFoundException, is BlockNotFoundException -> HttpStatus.NOT_FOUND
            is ConversationAccessDeniedException, is SupportCaseAccessDeniedException,
            is NotificationAccessDeniedException -> HttpStatus.FORBIDDEN
            is MessageContactInfoNotAllowedException -> HttpStatus.UNPROCESSABLE_CONTENT
            is InteractionBlockedException, is DuplicateBlockException, is ConversationClosedException, is MessageIdempotencyConflictException,
            is ActiveDisputeExistsException, is ReportInvalidTransitionException,
            is SupportCaseInvalidTransitionException -> HttpStatus.CONFLICT
            else -> HttpStatus.BAD_REQUEST
        }
        return problem(status, exception.code, exception.message ?: status.reasonPhrase, request)
    }

    @ExceptionHandler(FeedbackException::class)
    fun feedback(exception: FeedbackException, request: HttpServletRequest): ResponseEntity<ProblemDetail> {
        val status = when (exception) {
            is FeedbackBookingNotFoundException, is FeedbackNotFoundException -> HttpStatus.NOT_FOUND
            is FeedbackNotAllowedException, is CustomerReviewsAccessDeniedException -> HttpStatus.FORBIDDEN
            is FeedbackAlreadyExistsException -> HttpStatus.CONFLICT
            else -> HttpStatus.BAD_REQUEST
        }
        return problem(status, exception.code, exception.message ?: status.reasonPhrase, request)
    }

    @ExceptionHandler(MaxUploadSizeExceededException::class)
    fun multipartTooLarge(request: HttpServletRequest): ResponseEntity<ProblemDetail> =
        problem(HttpStatus.PAYLOAD_TOO_LARGE, "UPLOAD_TOO_LARGE", "Multipart request exceeds the configured limit", request)

    @ExceptionHandler(MissingServletRequestPartException::class)
    fun missingPart(exception: MissingServletRequestPartException, request: HttpServletRequest): ResponseEntity<ProblemDetail> =
        problem(HttpStatus.BAD_REQUEST, "request.invalid_body", "Missing multipart part: ${exception.requestPartName}", request)

    @ExceptionHandler(MultipartException::class)
    fun malformedMultipart(request: HttpServletRequest): ResponseEntity<ProblemDetail> =
        problem(HttpStatus.BAD_REQUEST, "request.invalid_body", "The multipart request is malformed", request)

    private fun problem(
        status: HttpStatus,
        code: String,
        detail: String,
        request: HttpServletRequest,
        extra: Map<String, Any> = emptyMap(),
    ): ResponseEntity<ProblemDetail> {
        val body = ProblemDetail.forStatusAndDetail(status, detail).apply {
            title = status.reasonPhrase
            instance = URI.create(request.requestURI)
            setProperty("code", code)
            setProperty("requestId", request.getAttribute(CORRELATION_ID_ATTRIBUTE)?.toString())
            extra.forEach(::setProperty)
        }
        return ResponseEntity.status(status).body(body)
    }
}
