package com.fintech.wallet_service.common.exception;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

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
			}
		}

		return buildResponse(HttpStatus.CONFLICT, "Conflict", message, request);
	}
}
