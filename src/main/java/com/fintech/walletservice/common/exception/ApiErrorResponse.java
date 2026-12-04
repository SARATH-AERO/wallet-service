package com.fintech.walletservice.common.exception;

import com.fintech.walletservice.common.observability.RequestCorrelationFilter;
import org.slf4j.MDC;

import java.time.Instant;
import java.util.Map;

public record ApiErrorResponse(
		Instant timestamp,
		int status,
		String error,
		String message,
		String path,
		String traceId,
		Map<String, String> validationErrors
) {
	public static ApiErrorResponse of(int status, String error, String message, String path) {
		return new ApiErrorResponse(
				Instant.now(),
				status,
				error,
				message,
				path,
				MDC.get(RequestCorrelationFilter.TRACE_ID_MDC_KEY),
				null
		);
	}

	public static ApiErrorResponse withValidation(
			int status,
			String error,
			String message,
			String path,
			Map<String, String> validationErrors
	) {
		return new ApiErrorResponse(
				Instant.now(),
				status,
				error,
				message,
				path,
				MDC.get(RequestCorrelationFilter.TRACE_ID_MDC_KEY),
				validationErrors
		);
	}
}