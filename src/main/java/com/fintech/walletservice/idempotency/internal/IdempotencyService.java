package com.fintech.walletservice.idempotency.internal;

import com.fintech.walletservice.common.exception.IdempotencyConflictException;
import com.fintech.walletservice.common.exception.IdempotencyInProgressException;
import com.fintech.walletservice.common.observability.WalletMetrics;
import com.fintech.walletservice.idempotency.IdempotencyFacade;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.function.Supplier;

@Service
public class IdempotencyService implements IdempotencyFacade {

	private static final Duration KEY_TTL = Duration.ofHours(24);
	private static final Duration IN_PROGRESS_TIMEOUT = Duration.ofSeconds(30);
	private static final ThreadLocal<ClaimContext> CURRENT_CLAIM = new ThreadLocal<>();

	private final IdempotencyRepository idempotencyRepository;
	private final ObjectMapper objectMapper;
	private final TransactionTemplate requiresNewTx;
	private final WalletMetrics walletMetrics;

	@Autowired
	public IdempotencyService(
			IdempotencyRepository idempotencyRepository,
			ObjectMapper objectMapper,
			PlatformTransactionManager transactionManager,
			WalletMetrics walletMetrics
	) {
		this.idempotencyRepository = idempotencyRepository;
		this.objectMapper = objectMapper;
		this.requiresNewTx = new TransactionTemplate(transactionManager);
		this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		this.walletMetrics = walletMetrics;
	}

	public IdempotencyService(
			IdempotencyRepository idempotencyRepository,
			ObjectMapper objectMapper,
			PlatformTransactionManager transactionManager
	) {
		this(idempotencyRepository, objectMapper, transactionManager, new WalletMetrics(new SimpleMeterRegistry()));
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
		String claimToken = UUID.randomUUID().toString();

		boolean claimed = tryClaimKey(keyId, requestHash, claimToken);
		if (!claimed) {
			IdempotencyResult<T> existingResult = handleExistingKey(keyId, requestHash, claimToken, responseType);
			if (existingResult != null) {
				return existingResult;
			}
		}

		ClaimContext context = new ClaimContext(trimmedKey, claimToken);
		CURRENT_CLAIM.set(context);
		try {
			T result = action.get();

			if (!context.completedInCallerTx) {
				String responseJson = serialize(result);
				Integer updated = requiresNewTx.execute(status ->
						idempotencyRepository.markCompletedIfOwner(
								userId, trimmedKey, claimToken, successHttpStatus, responseJson
						)
				);
				if (updated == null || updated == 0) {
					walletMetrics.incrementIdempotencyConflict();
					throw new IdempotencyConflictException(
							"Idempotency lease expired and was reclaimed by another request; verify transaction status"
					);
				}
			}

			return new IdempotencyResult<>(successHttpStatus, result);
		} catch (RuntimeException ex) {
			requiresNewTx.executeWithoutResult(status ->
					idempotencyRepository.markFailedIfOwner(userId, trimmedKey, claimToken)
			);
			throw ex;
		} finally {
			CURRENT_CLAIM.remove();
		}
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void completeInCurrentTransaction(
			Long userId,
			String idempotencyKey,
			int successHttpStatus,
			Object responseBody
	) {
		ClaimContext context = CURRENT_CLAIM.get();
		if (context == null) {
			return;
		}

		String responseJson = serialize(responseBody);
		int updated = idempotencyRepository.markCompletedIfOwner(
				userId,
				context.idempotencyKey,
				context.claimToken,
				successHttpStatus,
				responseJson
		);
		if (updated == 0) {
			walletMetrics.incrementIdempotencyConflict();
			throw new IdempotencyConflictException(
					"Idempotency lease expired and was reclaimed by another request; rolling back transaction"
			);
		}
		context.completedInCallerTx = true;
	}

	private boolean tryClaimKey(IdempotencyKeyId keyId, String requestHash, String claimToken) {
		Integer inserted = requiresNewTx.execute(status ->
				idempotencyRepository.tryInsertClaim(
						keyId.getUserId(),
						keyId.getIdempotencyKey(),
						requestHash,
						claimToken,
						Instant.now().plus(KEY_TTL)
				)
		);
		return inserted != null && inserted == 1;
	}

	private <T> IdempotencyResult<T> handleExistingKey(
			IdempotencyKeyId keyId,
			String requestHash,
			String claimToken,
			Class<T> responseType
	) {
		IdempotencyKey existing = requiresNewTx.execute(status ->
				idempotencyRepository.findById(keyId)
						.orElseThrow(() -> {
							walletMetrics.incrementIdempotencyConflict();
							return new IdempotencyInProgressException("Concurrent request in progress");
						})
		);

		if (!existing.getRequestHash().equals(requestHash)) {
			walletMetrics.incrementIdempotencyConflict();
			throw new IdempotencyConflictException("Idempotency-Key was already used with a different request payload");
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
								claimToken,
								staleBefore,
								Instant.now().plus(KEY_TTL)
						)
				);
				if (reclaimed != null && reclaimed == 1) {
					return null;
				}
			}
			walletMetrics.incrementIdempotencyConflict();
			throw new IdempotencyInProgressException("A request with this Idempotency-Key is currently being processed");
		}

		walletMetrics.incrementIdempotencyConflict();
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

	private static final class ClaimContext {
		final String idempotencyKey;
		final String claimToken;
		boolean completedInCallerTx;

		ClaimContext(String idempotencyKey, String claimToken) {
			this.idempotencyKey = idempotencyKey;
			this.claimToken = claimToken;
		}
	}
}