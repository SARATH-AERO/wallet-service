package com.fintech.walletservice.idempotency.internal;

import com.fintech.walletservice.common.exception.IdempotencyConflictException;
import com.fintech.walletservice.common.exception.IdempotencyInProgressException;
import com.fintech.walletservice.idempotency.IdempotencyFacade;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.function.Supplier;

@Service
public class IdempotencyService implements IdempotencyFacade {

	private static final Duration KEY_TTL = Duration.ofHours(24);
	private static final Duration IN_PROGRESS_TIMEOUT = Duration.ofSeconds(30);

	private final IdempotencyRepository idempotencyRepository;
	private final ObjectMapper          objectMapper;
	private final TransactionTemplate requiresNewTx;

	public IdempotencyService(
			IdempotencyRepository idempotencyRepository,
			ObjectMapper objectMapper,
			PlatformTransactionManager transactionManager
	) {
		this.idempotencyRepository = idempotencyRepository;
		this.objectMapper = objectMapper;
		this.requiresNewTx = new TransactionTemplate(transactionManager);
		this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
	}

	@Override
	public <T> IdempotencyResult<T> executeIdempotent(
			Long userId,
			String idempotencyKey,
			Object requestPayload,
			int successHttpStatus,
			Class<T> responseType,
			Supplier<T> action
	) {
		String trimmedKey = (idempotencyKey == null) ? "" : idempotencyKey.trim();
		if (trimmedKey.isEmpty() || trimmedKey.length() > 64) {
			throw new IllegalArgumentException("Idempotency-Key header is required (1–64 chars)");
		}

		String requestHash = sha256(serialize(requestPayload));
		IdempotencyKeyId keyId = new IdempotencyKeyId(userId, trimmedKey);

		// 1. Try to claim the key in an isolated REQUIRES_NEW transaction
		boolean claimed = tryClaimKey(keyId, requestHash);
		if (!claimed) {
			IdempotencyResult<T> existingResult = handleExistingKey(keyId, requestHash, responseType);
			if (existingResult != null) {
				return existingResult;
			}
			// If null, we atomically reclaimed a stale IN_PROGRESS key -> fall through and execute action!
		}

		// 2. Execute the business action
		try {
			T result = action.get();
			String responseJson = serialize(result);

			requiresNewTx.executeWithoutResult(status -> {
				IdempotencyKey key = idempotencyRepository.findById(keyId)
						.orElseThrow(() -> new IllegalStateException("Idempotency key disappeared: " + trimmedKey));
				key.markCompleted(successHttpStatus, responseJson);
				idempotencyRepository.save(key);
			});

			return new IdempotencyResult<>(successHttpStatus, result);
		} catch (RuntimeException ex) {
			requiresNewTx.executeWithoutResult(status ->
					idempotencyRepository.findById(keyId).ifPresent(key -> {
						key.markFailed();
						idempotencyRepository.save(key);
					})
			);
			throw ex;
		}
	}

	private boolean tryClaimKey(IdempotencyKeyId keyId, String requestHash) {
		Integer inserted = requiresNewTx.execute(status ->
				idempotencyRepository.tryInsertClaim(
						keyId.getUserId(),
						keyId.getIdempotencyKey(),
						requestHash,
						Instant.now().plus(KEY_TTL)
				)
		);
		return inserted != null && inserted == 1;
	}

	private <T> IdempotencyResult<T> handleExistingKey(
			IdempotencyKeyId keyId,
			String requestHash,
			Class<T> responseType
	) {
		IdempotencyKey existing = requiresNewTx.execute(status ->
				idempotencyRepository.findById(keyId)
						.orElseThrow(() -> new IdempotencyInProgressException("Concurrent request in progress"))
		);

		if (!existing.getRequestHash().equals(requestHash)) {
			throw new IdempotencyConflictException("Idempotency-Key was already used with a different request payload");
		}

		if (existing.getStatus() == IdempotencyStatus.COMPLETED) {
			T cachedBody = deserialize(existing.getResponseBody(), responseType);
			return new IdempotencyResult<>(existing.getResponseCode(), cachedBody);
		}

		if (existing.getStatus() == IdempotencyStatus.COMPLETED) {
			T cachedBody = deserialize(existing.getResponseBody(), responseType);
			int statusCode = (existing.getResponseCode() != null)
					? existing.getResponseCode()
					: HttpStatus.OK.value();
			return new IdempotencyResult<>(statusCode, cachedBody);
		}

		if (existing.getStatus() == IdempotencyStatus.IN_PROGRESS) {
			Instant staleBefore = Instant.now().minus(IN_PROGRESS_TIMEOUT);
			if (existing.getCreatedAt() != null && existing.getCreatedAt().isBefore(staleBefore)) {
				Integer reclaimed = requiresNewTx.execute(status ->
						idempotencyRepository.tryReclaimStaleClaim(
								keyId.getUserId(),
								keyId.getIdempotencyKey(),
								staleBefore,
								Instant.now().plus(KEY_TTL)
						)
				);
				if (reclaimed != null && reclaimed == 1) {
					return null; // Caller will now execute action.get()
				}
			}
			throw new IdempotencyInProgressException("A request with this Idempotency-Key is currently being processed");
		}

		throw new IdempotencyConflictException("Previous request with this Idempotency-Key failed; generate a new key to retry");
	}

	private String serialize(Object obj) {
		try {
			return objectMapper.writeValueAsString(obj);
		} catch (Exception ex) {
			throw new IllegalStateException("Failed to serialize idempotency payload", ex);
		}
	}

	private <T> T deserialize(String json, Class<T> type) {
		try {
			return objectMapper.readValue(json, type);
		} catch (Exception ex) {
			throw new IllegalStateException("Failed to deserialize cached idempotency response", ex);
		}
	}

	private String sha256(String input) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(hash);
		} catch (Exception ex) {
			throw new IllegalStateException("SHA-256 unavailable", ex);
		}
	}
}