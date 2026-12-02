package com.fintech.walletservice.common.exception;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.security.access.AccessDeniedException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	// 400 - Bean Validation failures (@Valid)
	@ExceptionHandler(MethodArgumentNotValidException.class)
	public ResponseEntity<ApiErrorResponse> handleValidationErrors(
			MethodArgumentNotValidException ex,
			HttpServletRequest request
	) {
		Map<String, String> fieldErrors = new LinkedHashMap<>();
		for (FieldError err : ex.getBindingResult().getFieldErrors()) {
			fieldErrors.put(err.getField(), err.getDefaultMessage());
		}

		ApiErrorResponse body = ApiErrorResponse.withValidation(
				HttpStatus.BAD_REQUEST.value(),
				"Validation Failed",
				"Request contains invalid fields",
				request.getRequestURI(),
				fieldErrors
		);
		return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
	}

	// 400 - General bad arguments
	@ExceptionHandler(IllegalArgumentException.class)
	public ResponseEntity<ApiErrorResponse> handleIllegalArgument(
			IllegalArgumentException ex,
			HttpServletRequest request
	) {
		return buildResponse(HttpStatus.BAD_REQUEST, "Bad Request", ex.getMessage(), request);
	}

	// 401 - Bad credentials on login
	@ExceptionHandler(BadCredentialsException.class)
	public ResponseEntity<ApiErrorResponse> handleBadCredentials(
			BadCredentialsException ex,
			HttpServletRequest request
	) {
		return buildResponse(HttpStatus.UNAUTHORIZED, "Unauthorized", ex.getMessage(), request);
	}

	// 403 - Blocked / Closed user account
	@ExceptionHandler(AccountBlockedException.class)
	public ResponseEntity<ApiErrorResponse> handleBlockedUser(
			AccountBlockedException ex,
			HttpServletRequest request
	) {
		return buildResponse(HttpStatus.FORBIDDEN, "Forbidden", ex.getMessage(), request);
	}

	// 404 - Missing wallet or user
	@ExceptionHandler(ResourceNotFoundException.class)
	public ResponseEntity<ApiErrorResponse> handleNotFound(
			ResourceNotFoundException ex,
			HttpServletRequest request
	) {
		return buildResponse(HttpStatus.NOT_FOUND, "Not Found", ex.getMessage(), request);
	}

	// 409 - Duplicate email, mobile, or currency wallet
	@ExceptionHandler(DuplicateResourceException.class)
	public ResponseEntity<ApiErrorResponse> handleDuplicate(
			DuplicateResourceException ex,
			HttpServletRequest request
	) {
		return buildResponse(HttpStatus.CONFLICT, "Conflict", ex.getMessage(), request);
	}

	private ResponseEntity<ApiErrorResponse> buildResponse(
			HttpStatus status,
			String error,
			String message,
			HttpServletRequest request
	) {
		ApiErrorResponse body = ApiErrorResponse.of(status.value(), error, message, request.getRequestURI());
		return ResponseEntity.status(status).body(body);
	}

	@ExceptionHandler( DataIntegrityViolationException.class)
	public ResponseEntity<ApiErrorResponse> handleDataIntegrityViolation(
			DataIntegrityViolationException ex,
			HttpServletRequest request
	) {
		String message = "Resource already exists or violates a data constraint";
		String cause = ex.getMostSpecificCause().getMessage();

		if (cause != null) {
			if (cause.contains("uk_users_email")) {
				message = "Email already registered";
			} else if (cause.contains("uk_users_mobile")) {
				message = "Mobile number already registered";
			} else if (cause.contains("uk_wallets_user_currency")) {
				message = "Wallet already exists for this currency";
			} else if (cause.contains("uk_transactions_user_idem")) {
				message = "Transaction already recorded for this Idempotency-Key";
			}
		}

		return buildResponse(HttpStatus.CONFLICT, "Conflict", message, request);
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<ApiErrorResponse> handleUnhandledException(
			Exception ex,
			HttpServletRequest request
	) {
		// 1. Log the full stack trace server-side (passing 'ex' as the last argument prints the full stack trace)
		log.error("Unhandled exception occurred on {} {}", request.getMethod(), request.getRequestURI(), ex);

		// 2. Return a sanitized 500 response without leaking ex.getMessage() or SQL/stack details
		ApiErrorResponse errorResponse = new ApiErrorResponse(
				Instant.now(),
				HttpStatus.INTERNAL_SERVER_ERROR.value(),
				HttpStatus.INTERNAL_SERVER_ERROR.getReasonPhrase(),
				"An unexpected internal error occurred. Please try again later.",
				request.getRequestURI(),
				null
		);

		return ResponseEntity
				.status(HttpStatus.INTERNAL_SERVER_ERROR)
				.body(errorResponse);
	}

	// Add inside GlobalExceptionHandler:
	@ExceptionHandler( AccessDeniedException.class)
	public ResponseEntity<ApiErrorResponse> handleAccessDenied(
			AccessDeniedException ex,
			HttpServletRequest request
	) {
		return buildResponse(HttpStatus.FORBIDDEN, "Forbidden", ex.getMessage(), request);
	}

	// 403 - Frozen or Closed wallet
	@ExceptionHandler(WalletNotActiveException.class)
	public ResponseEntity<ApiErrorResponse> handleWalletNotActive(
			WalletNotActiveException ex,
			HttpServletRequest request
	) {
		return buildResponse(HttpStatus.FORBIDDEN, "Forbidden", ex.getMessage(), request);
	}

	// 422 - Insufficient available balance
	@ExceptionHandler(InsufficientBalanceException.class)
	public ResponseEntity<ApiErrorResponse> handleInsufficientBalance(
			InsufficientBalanceException ex,
			HttpServletRequest request
	) {
		return buildResponse(HttpStatus.UNPROCESSABLE_ENTITY, "Unprocessable Entity", ex.getMessage(), request);
	}

	// 422 - Same Idempotency-Key reused with a different request payload
	@ExceptionHandler(IdempotencyConflictException.class)
	public ResponseEntity<ApiErrorResponse> handleIdempotencyConflict(
			IdempotencyConflictException ex,
			HttpServletRequest request
	) {
		return buildResponse(HttpStatus.UNPROCESSABLE_ENTITY, "Unprocessable Entity", ex.getMessage(), request);
	}

	// 409 - Duplicate request currently in flight
	@ExceptionHandler(IdempotencyInProgressException.class)
	public ResponseEntity<ApiErrorResponse> handleIdempotencyInProgress(
			IdempotencyInProgressException ex,
			HttpServletRequest request
	) {
		return buildResponse(HttpStatus.CONFLICT, "Conflict", ex.getMessage(), request);
	}

	// 400 - Missing required request header (e.g., Idempotency-Key)
	@ExceptionHandler( MissingRequestHeaderException.class)
	public ResponseEntity<ApiErrorResponse> handleMissingHeader(
			MissingRequestHeaderException ex,
			HttpServletRequest request
	) {
		String message = "Missing required header: " + ex.getHeaderName();
		return buildResponse(HttpStatus.BAD_REQUEST, "Bad Request", message, request);
	}

	// 409 - Database pessimistic lock timeout under high contention
	@ExceptionHandler(PessimisticLockingFailureException.class)
	public ResponseEntity<ApiErrorResponse> handlePessimisticLockFailure(
			PessimisticLockingFailureException ex,
			HttpServletRequest request
	) {
		String message = "Resource is temporarily busy due to concurrent activity. Please retry.";
		return buildResponse(HttpStatus.CONFLICT, "Conflict", message, request);
	}

	// 503 - Transient state (e.g., webhook arrived before Step C committed)
	@ExceptionHandler(TransactionNotReadyException.class)
	public ResponseEntity<ApiErrorResponse> handleTransactionNotReady(
			TransactionNotReadyException ex,
			HttpServletRequest request
	) {
		return buildResponse(HttpStatus.SERVICE_UNAVAILABLE, "Service Unavailable", ex.getMessage(), request);
	}

	// 422 - Refund exceeds remaining refundable amount
	@ExceptionHandler(RefundExceedsRemainingAmountException.class)
	public ResponseEntity<ApiErrorResponse> handleRefundExceedsRemaining(
			RefundExceedsRemainingAmountException ex,
			HttpServletRequest request
	) {
		return buildResponse(HttpStatus.UNPROCESSABLE_ENTITY, "Unprocessable Entity", ex.getMessage(), request);
	}

	// 422 - Operation invalid for current transaction type or lifecycle state
	@ExceptionHandler(InvalidTransactionStateException.class)
	public ResponseEntity<ApiErrorResponse> handleInvalidTransactionState(
			InvalidTransactionStateException ex,
			HttpServletRequest request
	) {
		return buildResponse(HttpStatus.UNPROCESSABLE_ENTITY, "Unprocessable Entity", ex.getMessage(), request);
	}

	// 422 - Invalid merchant lifecycle state transition (e.g., reactivating/suspending CLOSED merchant)
	@ExceptionHandler(InvalidMerchantStateException.class)
	public ResponseEntity<ApiErrorResponse> handleInvalidMerchantState(
			InvalidMerchantStateException ex,
			HttpServletRequest request
	) {
		return buildResponse(HttpStatus.UNPROCESSABLE_ENTITY, "Unprocessable Entity", ex.getMessage(), request);
	}
}
