package com.fintech.walletservice.transaction.internal;

import com.fintech.walletservice.common.observability.WalletMetrics;
import com.fintech.walletservice.common.util.MoneyUtils;
import com.fintech.walletservice.idempotency.IdempotencyFacade;
import com.fintech.walletservice.idempotency.IdempotencyFacade.IdempotencyResult;
import com.fintech.walletservice.ledger.LedgerFacade;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.transaction.api.dto.TransferRequest;
import com.fintech.walletservice.user.UserFacade;
import com.fintech.walletservice.wallet.WalletFacade;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class TransferService {

	private static final Set<String> SUPPORTED_CURRENCIES = Set.of("INR");

	private final TransactionRepository transactionRepository;
	private final UserFacade userFacade;
	private final WalletFacade walletFacade;
	private final LedgerFacade ledgerFacade;
	private final IdempotencyFacade idempotencyFacade;
	private final TransactionTemplate transactionTemplate;

	private final WalletMetrics walletMetrics;

	@Autowired
	public TransferService(
			TransactionRepository transactionRepository,
			UserFacade userFacade,
			WalletFacade walletFacade,
			LedgerFacade ledgerFacade,
			IdempotencyFacade idempotencyFacade,
			TransactionTemplate transactionTemplate,
			WalletMetrics walletMetrics
	) {
		this.transactionRepository = transactionRepository;
		this.userFacade = userFacade;
		this.walletFacade = walletFacade;
		this.ledgerFacade = ledgerFacade;
		this.idempotencyFacade = idempotencyFacade;
		this.transactionTemplate = transactionTemplate;
		this.walletMetrics = walletMetrics;
	}

	TransferService(
			TransactionRepository transactionRepository,
			UserFacade userFacade,
			WalletFacade walletFacade,
			LedgerFacade ledgerFacade,
			IdempotencyFacade idempotencyFacade,
			TransactionTemplate transactionTemplate
	) {
		this(transactionRepository, userFacade, walletFacade, ledgerFacade, idempotencyFacade,
				transactionTemplate, new WalletMetrics(new SimpleMeterRegistry()));
	}

	public IdempotencyResult<TransactionResponse> transfer(
			Long senderUserId,
			String idempotencyKey,
			TransferRequest request
	) {
		String currency = (request.currency() == null || request.currency().isBlank())
				? "INR"
				: request.currency().toUpperCase().trim();

		if (!SUPPORTED_CURRENCIES.contains(currency)) {
			throw new IllegalArgumentException("Unsupported currency for transfer: " + currency);
		}

		BigDecimal scaledAmount = MoneyUtils.requirePositiveScale4(request.amount(), "Amount");
		TransferRequest normalizedRequest = new TransferRequest(
				request.receiverEmail().toLowerCase().trim(),
				scaledAmount,
				currency
		);

		String trimmedKey = (idempotencyKey == null) ? "" : idempotencyKey.trim();
		return idempotencyFacade.executeIdempotent(
				senderUserId,
				trimmedKey,
				normalizedRequest,
				HttpStatus.CREATED.value(),
				TransactionResponse.class,
				() -> executeP2PTransfer(senderUserId, trimmedKey, normalizedRequest)
		);
	}

	private TransactionResponse executeP2PTransfer(Long senderUserId, String idempotencyKey, TransferRequest request) {
		return transactionTemplate.execute(status -> {
			userFacade.ensureUserActive(senderUserId);
			Long receiverUserId = userFacade.getActiveUserIdByEmail(request.receiverEmail());

			if (senderUserId.equals(receiverUserId)) {
				throw new IllegalArgumentException("Cannot transfer funds to your own account");
			}

			var balances = walletFacade.executeAtomicTransfer(
					senderUserId, receiverUserId, request.currency(), request.amount()
			);

			String referenceId = "TXN_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase();
			Transaction txn = Transaction.builder()
					.referenceId(referenceId)
					.initiatedByUserId(senderUserId)
					.idempotencyKey(idempotencyKey)
					.type(TransactionType.P2P_TRANSFER)
					.sourceWalletId(balances.senderWalletId())
					.destinationWalletId(balances.receiverWalletId())
					.amount(request.amount())
					.currency(request.currency())
					.status(TransactionStatus.SUCCESS)
					.build();

			Transaction savedTxn = transactionRepository.save(txn);

			ledgerFacade.recordDoubleEntry(
					savedTxn.getId(),
					balances.senderWalletId(),
					balances.senderBalanceAfter(),
					balances.receiverWalletId(),
					balances.receiverBalanceAfter(),
					request.amount(),
					request.currency()
			);

			walletMetrics.recordTransaction(TransactionType.P2P_TRANSFER.name(), TransactionStatus.SUCCESS.name());

			TransactionResponse response = TransactionResponse.from(savedTxn);
			idempotencyFacade.completeInCurrentTransaction(
					senderUserId, idempotencyKey, HttpStatus.CREATED.value(), response
			);
			return response;
		});
	}

	@Transactional(readOnly = true)
	public Page<TransactionResponse> getTransactionHistory(
			Long userId,
			TransactionType type,
			TransactionStatus status,
			Instant from,
			Instant to,
			Pageable pageable
	) {
		List<Long> walletIds = walletFacade.getWalletIdsByUserId(userId);
		if (walletIds.isEmpty()) {
			return Page.empty(pageable);
		}
		Pageable unsortedPage = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize());
		LocalDateTime fromUtc = (from != null) ? LocalDateTime.ofInstant(from, ZoneOffset.UTC) : null;
		LocalDateTime toUtc = (to != null) ? LocalDateTime.ofInstant(to, ZoneOffset.UTC) : null;

		return transactionRepository.findHistoryForWallets(
				walletIds,
				type != null ? type.name() : null,
				status != null ? status.name() : null,
				fromUtc,
				toUtc,
				unsortedPage
		).map(TransactionResponse::from);
	}
}