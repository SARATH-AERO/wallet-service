package com.fintech.walletservice.transaction.internal;

import com.fintech.walletservice.common.exception.ResourceNotFoundException;
import com.fintech.walletservice.common.exception.TransactionNotReadyException;
import com.fintech.walletservice.common.util.MoneyUtils;
import com.fintech.walletservice.ledger.LedgerFacade;
import com.fintech.walletservice.transaction.api.dto.AddMoneyRequest;
import com.fintech.walletservice.transaction.api.dto.GatewayWebhookRequest;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.wallet.WalletFacade;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Set;
import java.util.UUID;

@Service
public class AddMoneyService {

	private final TransactionRepository transactionRepository;
	private final WalletFacade walletFacade;
	private final LedgerFacade ledgerFacade;
	private final SimulatedPaymentGatewayClient gatewayClient;
	private final TransactionTemplate transactionTemplate;
	public static final  Long        SYSTEM_ESCROW_USER_ID = 1L;
	private static final Set<String> SUPPORTED_CURRENCIES  = Set.of("INR");

	private static final Logger log = LoggerFactory.getLogger(AddMoneyService.class);

	public AddMoneyService(
			TransactionRepository transactionRepository,
			WalletFacade walletFacade,
			LedgerFacade ledgerFacade,
			SimulatedPaymentGatewayClient gatewayClient,
			TransactionTemplate transactionTemplate
	) {
		this.transactionRepository = transactionRepository;
		this.walletFacade = walletFacade;
		this.ledgerFacade = ledgerFacade;
		this.gatewayClient = gatewayClient;
		this.transactionTemplate = transactionTemplate;
	}

	/**
	 * 3-Step Transaction Boundary Split:
	 * Step A (DB Tx): Save INITIATED transaction and release DB connection.
	 * Step B (No Tx): Call external payment gateway.
	 * Step C (DB Tx): Update transaction to PENDING (or FAILED).
	 */
	public TransactionResponse initiateAddMoney(Long userId, AddMoneyRequest request) {
		return initiateAddMoney(userId, null, request);
	}

	public TransactionResponse initiateAddMoney(Long userId, String idempotencyKey, AddMoneyRequest request) {
		String currency = (request.currency() == null || request.currency().isBlank())
				? "INR"
				: request.currency().toUpperCase().trim();

		if (!SUPPORTED_CURRENCIES.contains(currency)) {
			throw new IllegalArgumentException("Unsupported currency for add-money: " + currency);
		}

		BigDecimal scaledAmount = MoneyUtils.requirePositiveScale4(request.amount(), "Amount");
		String normalizedKey = (idempotencyKey == null || idempotencyKey.isBlank()) ? null : idempotencyKey.trim();

		Long escrowWalletId = walletFacade.getActiveWalletIdByUserAndCurrency(SYSTEM_ESCROW_USER_ID, currency);
		Long userWalletId = walletFacade.getActiveWalletIdByUserAndCurrency(userId, currency);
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
					.amount(scaledAmount)
					.currency(currency)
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
			gatewayResult = gatewayClient.initiateCharge(referenceId, scaledAmount, currency);
		} catch (GatewayTimeoutException ex) {
			log.warn("Gateway timeout during add-money initiation for referenceId={}. "
					+ "Leaving transaction INITIATED for reconciliation.", referenceId, ex);
			return TransactionResponse.from(initiatedTxn);
		} catch (RuntimeException ex) {
			log.error("Unexpected error calling gateway for referenceId={}. "
					+ "Leaving transaction INITIATED for reconciliation.", referenceId, ex);
			return TransactionResponse.from(initiatedTxn);
		}

		// Step C: Lock row and update transaction status in a second short DB transaction
		SimulatedPaymentGatewayClient.GatewayInitResult finalResult = gatewayResult;
		Transaction updatedTxn = transactionTemplate.execute(status -> {
			Transaction txn = transactionRepository.findByIdForUpdate(initiatedTxn.getId())
					.orElseThrow(() -> new IllegalStateException("Transaction not found: " + initiatedTxn.getId()));

			if (txn.getStatus() != TransactionStatus.INITIATED) {
				return txn;
			}

			if (finalResult.accepted()) {
				txn.markPending(finalResult.externalGatewayRef());
			} else {
				txn.markFailed(finalResult.failureReason() != null ? finalResult.failureReason() : "Gateway rejected request");
			}
			return transactionRepository.save(txn);
		});

		return TransactionResponse.from(updatedTxn);
	}

	/**
	 * Locked, idempotent webhook handler.
	 */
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
		// Idempotency guard: already finalized (SUCCESS / FAILED / REVERSED) -> safe no-op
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
}