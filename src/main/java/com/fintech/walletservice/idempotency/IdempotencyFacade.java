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

	/**
	 * Marks the active idempotency claim COMPLETED inside the caller's open DB transaction,
	 * verifying lease ownership (lock_token). Throws IdempotencyConflictException (rolling back
	 * the caller's transaction) if the lease expired and was reclaimed by another worker.
	 */
	void completeInCurrentTransaction(
			Long userId,
			String idempotencyKey,
			int successHttpStatus,
			Object responseBody
	);

	record IdempotencyResult<T>(int httpStatus, T body) {}
}