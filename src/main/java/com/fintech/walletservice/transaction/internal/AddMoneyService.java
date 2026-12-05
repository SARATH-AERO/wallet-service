package com.fintech.walletservice.transaction.internal;

import com.fintech.walletservice.common.exception.ResourceNotFoundException;
import com.fintech.walletservice.common.exception.TransactionNotReadyException;
import com.fintech.walletservice.common.observability.WalletMetrics;
import com.fintech.walletservice.common.util.MoneyUtils;
import com.fintech.walletservice.idempotency.IdempotencyFacade;
import com.fintech.walletservice.idempotency.IdempotencyFacade.IdempotencyResult;
import com.fintech.walletservice.ledger.LedgerFacade;
import com.fintech.walletservice.transaction.api.dto.AddMoneyRequest;
import com.fintech.walletservice.transaction.api.dto.GatewayWebhookRequest;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.user.UserFacade;
import com.fintech.walletservice.wallet.WalletFacade;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;

@Service
public class AddMoneyService {

	public static final Long SYSTEM_ESCROW_USER_ID = 1L;
	private static final Set<String> SUPPORTED_CURRENCIES = Set.of("INR");
	private static final Logger log = LoggerFactory.getLogger(AddMoneyService.class);

	private final TransactionRepository transactionRepository;
	private final UserFacade userFacade;
	private final WalletFacade walletFacade;
	private final LedgerFacade ledgerFacade;
	private final IdempotencyFacade idempotencyFacade;
	private final SimulatedPaymentGatewayClient gatewayClient;
	private final TransactionTemplate transactionTemplate;
	private final WalletMetrics walletMetrics;

	@Autowired
	public AddMoneyService(
			TransactionRepository transactionRepository,
			UserFacade userFacade,
			WalletFacade walletFacade,
			LedgerFacade ledgerFacade,
			IdempotencyFacade idempotencyFacade,
			SimulatedPaymentGatewayClient gatewayClient,
			TransactionTemplate transactionTemplate,
			WalletMetrics walletMetrics
	) {
		this.transactionRepository = transactionRepository;
		this.userFacade = userFacade;
		this.walletFacade = walletFacade;
		this.ledgerFacade = ledgerFacade;
		this.idempotencyFacade = idempotencyFacade;
		this.gatewayClient = gatewayClient;
		this.transactionTemplate = transactionTemplate;
		this.walletMetrics = walletMetrics;
	}

	AddMoneyService(
			TransactionRepository transactionRepository,
			WalletFacade walletFacade,
			LedgerFacade ledgerFacade,
			SimulatedPaymentGatewayClient gatewayClient,
			TransactionTemplate transactionTemplate
	) {
		this(
				transactionRepository,
				new NoOpUserFacade(),
				walletFacade,
				ledgerFacade,
				null,
				gatewayClient,
				transactionTemplate,
				new WalletMetrics(new SimpleMeterRegistry())
		);
	}

	public TransactionResponse initiateAddMoney(Long userId, AddMoneyRequest request) {
		AddMoneyRequest normalizedRequest = normalizeRequest(request);
		return executeAddMoney(userId, null, normalizedRequest);
	}

	public IdempotencyResult<TransactionResponse> initiateAddMoney(
			Long userId,
			String idempotencyKey,
			AddMoneyRequest request
	) {
		AddMoneyRequest normalizedRequest = normalizeRequest(request);
		String trimmedKey = (idempotencyKey == null) ? "" : idempotencyKey.trim();

		return idempotencyFacade.executeIdempotent(
				userId,
				trimmedKey,
				normalizedRequest,
				HttpStatus.ACCEPTED.value(),
				TransactionResponse.class,
				() -> executeAddMoney(userId, trimmedKey, normalizedRequest)
		);
	}

	private AddMoneyRequest normalizeRequest(AddMoneyRequest request) {
		String currency = (request.currency() == null || request.currency().isBlank())
				? "INR"
				: request.currency().toUpperCase().trim();

		if (!SUPPORTED_CURRENCIES.contains(currency)) {
			throw new IllegalArgumentException("Unsupported currency for add-money: " + currency);
		}

		BigDecimal scaledAmount = MoneyUtils.requirePositiveScale4(request.amount(), "Amount");
		return new AddMoneyRequest(scaledAmount, currency);
	}

	private TransactionResponse executeAddMoney(Long userId, String normalizedKey, AddMoneyRequest request) {
		userFacade.ensureUserActive(userId);

		Long escrowWalletId = walletFacade.getActiveWalletIdByUserAndCurrency(SYSTEM_ESCROW_USER_ID, request.currency());
		Long userWalletId = walletFacade.getActiveWalletIdByUserAndCurrency(userId, request.currency());
		String generatedRef = "TXN_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase();

		// Step A: Idempotently check existing row or persist INITIATED record in a short DB transaction
		Transaction initiatedTxn = transactionTemplate.execute(status -> {
			if (normalizedKey != null) {
				var existing = transactionRepository.findByInitiatedByUserIdAndIdempotencyKey(userId, normalizedKey);
				if (existing.isPresent()) {
					return existing.get();
				}
			}

			Transaction txn = Transaction.builder()
					.referenceId(generatedRef)
					.initiatedByUserId(userId)
					.idempotencyKey(normalizedKey)
					.type(TransactionType.ADD_MONEY)
					.sourceWalletId(escrowWalletId)
					.destinationWalletId(userWalletId)
					.amount(request.amount())
					.currency(request.currency())
					.status(TransactionStatus.INITIATED)
					.build();
			return transactionRepository.save(txn);
		});

		if (initiatedTxn.getStatus() != TransactionStatus.INITIATED) {
			return TransactionResponse.from(initiatedTxn);
		}

		String referenceId = initiatedTxn.getReferenceId();

		// Step B: Call external gateway OUTSIDE any DB transaction
		SimulatedPaymentGatewayClient.GatewayInitResult gatewayResult;
		try {
			gatewayResult = gatewayClient.initiateCharge(referenceId, request.amount(), request.currency());
		} catch (GatewayTimeoutException ex) {
			log.warn("Gateway timeout during add-money initiation for referenceId={}. "
					+ "Leaving transaction INITIATED for reconciliation.", referenceId, ex);
			return TransactionResponse.from(initiatedTxn);
		} catch (RuntimeException ex) {
			log.error("Unexpected error calling gateway for referenceId={}. "
					+ "Leaving transaction INITIATED for reconciliation.", referenceId, ex);
			return TransactionResponse.from(initiatedTxn);
		}

		// Step C: Lock row, update status, and finalize idempotency lease atomically
		SimulatedPaymentGatewayClient.GatewayInitResult finalResult = gatewayResult;
		return transactionTemplate.execute(status -> {
			Transaction txn = transactionRepository.findByIdForUpdate(initiatedTxn.getId())
					.orElseThrow(() -> new IllegalStateException("Transaction not found: " + initiatedTxn.getId()));

			if (txn.getStatus() == TransactionStatus.INITIATED) {
				if (finalResult.accepted()) {
					txn.markPending(finalResult.externalGatewayRef());
				} else {
					txn.markFailed(finalResult.failureReason() != null ? finalResult.failureReason() : "Gateway rejected request");
					walletMetrics.recordTransaction(txn.getType().name(), txn.getStatus().name());
				}
				txn = transactionRepository.save(txn);
			}

			TransactionResponse response = TransactionResponse.from(txn);
			if (idempotencyFacade != null && normalizedKey != null) {
				idempotencyFacade.completeInCurrentTransaction(
						userId, normalizedKey, HttpStatus.ACCEPTED.value(), response
				);
			}
			return response;
		});
	}

	@Transactional
	public void handleGatewayCallback(GatewayWebhookRequest request) {
		Transaction txn = transactionRepository.findByExternalGatewayRefForUpdate(request.externalGatewayRef())
				.orElseThrow(() -> new ResourceNotFoundException(
						"Transaction not found for gateway ref: " + request.externalGatewayRef()
				));
		processGatewayCallback(txn, request);
	}

	@Transactional(propagation = Propagation.MANDATORY)
	void processGatewayCallback(Transaction txn, GatewayWebhookRequest request) {
		if (txn.getStatus() == TransactionStatus.INITIATED) {
			throw new TransactionNotReadyException(
					"Transaction " + txn.getReferenceId() + " is still initializing; retry webhook"
			);
		}
		if (txn.getStatus() != TransactionStatus.PENDING) {
			return;
		}

		if ("SUCCESS".equalsIgnoreCase(request.status())) {
			Long escrowWalletId = txn.getSourceWalletId();
			Long userWalletId = txn.getDestinationWalletId();

			var balances = walletFacade.executeAtomicWalletTransferByIds(
					escrowWalletId, userWalletId, txn.getAmount()
			);

			ledgerFacade.recordDoubleEntry(
					txn.getId(),
					escrowWalletId,
					balances.sourceBalanceAfter(),
					userWalletId,
					balances.destinationBalanceAfter(),
					txn.getAmount(),
					txn.getCurrency()
			);

			txn.markSuccess();
		} else if ("FAILED".equalsIgnoreCase(request.status())) {
			txn.markFailed(request.failureReason() != null ? request.failureReason() : "Payment failed at gateway");
		} else {
			throw new IllegalArgumentException("Unsupported webhook status: " + request.status());
		}

		transactionRepository.save(txn);
		walletMetrics.recordTransaction(txn.getType().name(), txn.getStatus().name());
	}

	@Transactional(readOnly = true)
	public TransactionResponse getTransactionStatus(Long userId, String referenceId) {
		Transaction txn = transactionRepository.findByReferenceId(referenceId)
				.orElseThrow(() -> new ResourceNotFoundException("Transaction not found: " + referenceId));

		boolean ownsSource = walletFacade.isWalletOwnedByUser(txn.getSourceWalletId(), userId);
		boolean ownsDest = txn.getDestinationWalletId() != null
				&& walletFacade.isWalletOwnedByUser(txn.getDestinationWalletId(), userId);

		if (!ownsSource && !ownsDest) {
			throw new AccessDeniedException("You do not have permission to view this transaction");
		}

		return TransactionResponse.from(txn);
	}

	private static final class NoOpUserFacade implements UserFacade {
		@Override public void ensureUserActive(Long userId) {}
		@Override public Long getActiveUserIdByEmail(String email) { throw new UnsupportedOperationException(); }
		@Override public String getUserEmailById(Long userId) { throw new UnsupportedOperationException(); }
		@Override public Long createUserWithRole(String n, String e, String m, String p, String r) { throw new UnsupportedOperationException(); }
	}
}