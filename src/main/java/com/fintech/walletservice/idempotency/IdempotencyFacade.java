package com.fintech.walletservice.idempotency;

import java.util.function.Supplier;

public interface IdempotencyFacade {

	<T> IdempotencyResult<T> executeIdempotent(
			Long userId,
			String idempotencyKey,
			Object requestPayload,
			int successHttpStatus,
			Class<T> responseType,
			Supplier<T> action
	);

	record IdempotencyResult<T>(int httpStatus, T body) {}
}