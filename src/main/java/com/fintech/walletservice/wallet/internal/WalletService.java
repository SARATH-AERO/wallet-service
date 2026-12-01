package com.fintech.walletservice.wallet.internal;

import com.fintech.walletservice.common.exception.DuplicateResourceException;
import com.fintech.walletservice.common.exception.ResourceNotFoundException;
import com.fintech.walletservice.common.exception.WalletNotActiveException;
import com.fintech.walletservice.common.util.MoneyUtils;
import com.fintech.walletservice.wallet.WalletFacade;
import com.fintech.walletservice.wallet.api.dto.WalletResponse;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.stream.Stream;

@Service
public class WalletService implements WalletFacade {

	private final WalletRepository walletRepository;

	public WalletService(WalletRepository walletRepository) {
		this.walletRepository = walletRepository;
	}

	@Override
	@Transactional
	public Long createDefaultWallet(Long userId, String currency) {
		return createAndSaveWallet(userId, currency).getId();
	}

	@Transactional
	public WalletResponse createWalletForUser(Long userId, String currency) {
		Wallet wallet = createAndSaveWallet(userId, currency);
		return WalletResponse.from(wallet);
	}

	@Transactional(readOnly = true)
	public List<WalletResponse> getUserWallets(Long userId) {
		return walletRepository.findAllByUserId(userId).stream()
				.map(WalletResponse::from)
				.toList();
	}

	@Transactional(readOnly = true)
	public WalletResponse getUserWalletByCurrency(Long userId, String currency) {
		Wallet wallet = walletRepository.findByUserIdAndCurrency(userId, currency.toUpperCase().trim())
				.orElseThrow(() -> new ResourceNotFoundException("Wallet not found for currency: " + currency));
		return WalletResponse.from(wallet);
	}

	@Override
	@Transactional(readOnly = true)
	public Long getWalletIdByUserAndCurrency(Long userId, String currency) {
		Wallet wallet = walletRepository.findByUserIdAndCurrency(userId, currency.toUpperCase().trim())
				.orElseThrow(() -> new ResourceNotFoundException("Wallet not found for currency: " + currency));
		return wallet.getId();
	}

	@Override
	@Transactional(readOnly = true)
	public boolean isWalletOwnedByUser(Long walletId, Long userId) {
		return walletRepository.existsByIdAndUserId(walletId, userId);
	}

	@Override
	@Transactional(readOnly = true)
	public Long getActiveWalletIdByUserAndCurrency(Long userId, String currency) {
		Wallet wallet = walletRepository.findByUserIdAndCurrency(userId, currency.toUpperCase().trim())
				.orElseThrow(() -> new ResourceNotFoundException("Wallet not found for currency: " + currency));
		ensureWalletActive(wallet);
		return wallet.getId();
	}

	@Override
	@Transactional(readOnly = true)
	public List<Long> getWalletIdsByUserId(Long userId) {
		return walletRepository.findAllByUserId(userId).stream()
				.map(Wallet::getId)
				.toList();
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public TransferBalanceResult executeAtomicTransfer(
			Long senderUserId,
			Long receiverUserId,
			String currency,
			BigDecimal amount
	) {
		BigDecimal scaledAmount = validateAndScaleAmount(amount);
		String normalizedCurrency = currency.toUpperCase().trim();

		// 1. Single SELECT ... FOR UPDATE query in ascending ID order
		List<Wallet> wallets = walletRepository.findAllByUserIdsAndCurrencyForUpdate(
				List.of(senderUserId, receiverUserId), normalizedCurrency
		);

		Wallet senderWallet = wallets.stream()
				.filter(w -> w.getUserId().equals(senderUserId))
				.findFirst()
				.orElseThrow(() -> new ResourceNotFoundException("Sender wallet not found for currency: " + normalizedCurrency));

		Wallet receiverWallet = wallets.stream()
				.filter(w -> w.getUserId().equals(receiverUserId))
				.findFirst()
				.orElseThrow(() -> new ResourceNotFoundException("Receiver wallet not found for currency: " + normalizedCurrency));

		// 2. Domain methods validate status (WalletNotActiveException) & available balance
		senderWallet.debit(scaledAmount);
		receiverWallet.credit(scaledAmount);

		return new TransferBalanceResult(
				senderWallet.getId(),
				senderWallet.getBalance(),
				receiverWallet.getId(),
				receiverWallet.getBalance()
		);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public WalletPairBalanceResult executeAtomicWalletTransferByIds(
			Long sourceWalletId,
			Long destinationWalletId,
			BigDecimal amount
	) {
		if (sourceWalletId.equals(destinationWalletId)) {
			throw new IllegalArgumentException("Source and destination wallets must be distinct");
		}

		BigDecimal scaledAmount = validateAndScaleAmount(amount);
		List<Long> sortedIds = Stream.of(sourceWalletId, destinationWalletId)
				.sorted()
				.toList();

		// 1. Single SELECT ... FOR UPDATE query in ascending ID order
		List<Wallet> wallets = walletRepository.findAllByIdInForUpdate(sortedIds);

		Wallet sourceWallet = wallets.stream()
				.filter(w -> w.getId().equals(sourceWalletId))
				.findFirst()
				.orElseThrow(() -> new ResourceNotFoundException("Source wallet not found: " + sourceWalletId));

		Wallet destinationWallet = wallets.stream()
				.filter(w -> w.getId().equals(destinationWalletId))
				.findFirst()
				.orElseThrow(() -> new ResourceNotFoundException("Destination wallet not found: " + destinationWalletId));

		// 2. Debit & credit in-memory (flushed automatically at transaction commit)
		sourceWallet.debit(scaledAmount);
		destinationWallet.credit(scaledAmount);

		return new WalletPairBalanceResult(
				sourceWallet.getBalance(),
				destinationWallet.getBalance()
		);
	}

	private void ensureWalletActive(Wallet wallet) {
		if (wallet.getStatus() != WalletStatus.ACTIVE) {
			throw new WalletNotActiveException("Wallet " + wallet.getId() + " is not ACTIVE (current: " + wallet.getStatus() + ")");
		}
	}

	private Wallet createAndSaveWallet(Long userId, String currency) {
		String normalizedCurrency = currency.toUpperCase().trim();

		if (walletRepository.existsByUserIdAndCurrency(userId, normalizedCurrency)) {
			throw new DuplicateResourceException("Wallet already exists for currency: " + normalizedCurrency);
		}

		Wallet wallet = Wallet.builder()
				.userId(userId)
				.currency(normalizedCurrency)
				.balance(BigDecimal.ZERO.setScale(4, RoundingMode.UNNECESSARY))
				.blockedAmount(BigDecimal.ZERO.setScale(4, RoundingMode.UNNECESSARY))
				.status(WalletStatus.ACTIVE)
				.build();

		return walletRepository.save(wallet);
	}

	private BigDecimal validateAndScaleAmount(BigDecimal amount) {
		return MoneyUtils.requirePositiveScale4(amount, "Amount");
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void reserveFunds(Long walletId, BigDecimal amount) {
		BigDecimal scaledAmount = validateAndScaleAmount(amount);
		Wallet wallet = walletRepository.findByIdForUpdate(walletId)
				.orElseThrow(() -> new ResourceNotFoundException("Wallet not found: " + walletId));
		wallet.reserveFunds(scaledAmount);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public BigDecimal settleReservedFunds(Long walletId, BigDecimal amount) {
		BigDecimal scaledAmount = validateAndScaleAmount(amount);
		Wallet wallet = walletRepository.findByIdForUpdate(walletId)
				.orElseThrow(() -> new ResourceNotFoundException("Wallet not found: " + walletId));
		return wallet.settleReservedFunds(scaledAmount);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void releaseReservedFunds(Long walletId, BigDecimal amount) {
		BigDecimal scaledAmount = validateAndScaleAmount(amount);
		Wallet wallet = walletRepository.findByIdForUpdate(walletId)
				.orElseThrow(() -> new ResourceNotFoundException("Wallet not found: " + walletId));
		wallet.releaseReservedFunds(scaledAmount);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public WalletPairBalanceResult settleReservedWithdrawal(
			Long userWalletId,
			Long escrowWalletId,
			BigDecimal amount
	) {
		if (userWalletId.equals(escrowWalletId)) {
			throw new IllegalArgumentException("User and escrow wallets must be distinct");
		}

		BigDecimal scaledAmount = validateAndScaleAmount(amount);
		List<Long> sortedIds = Stream.of(userWalletId, escrowWalletId)
				.sorted()
				.toList();

		// Single SELECT ... FOR UPDATE in ascending ID order to prevent deadlocks
		List<Wallet> wallets = walletRepository.findAllByIdInForUpdate(sortedIds);

		Wallet userWallet = wallets.stream()
				.filter(w -> w.getId().equals(userWalletId))
				.findFirst()
				.orElseThrow(() -> new ResourceNotFoundException("User wallet not found: " + userWalletId));

		Wallet escrowWallet = wallets.stream()
				.filter(w -> w.getId().equals(escrowWalletId))
				.findFirst()
				.orElseThrow(() -> new ResourceNotFoundException("Escrow wallet not found: " + escrowWalletId));

		BigDecimal userBalanceAfter = userWallet.settleReservedFunds(scaledAmount);
		escrowWallet.credit(scaledAmount);

		return new WalletPairBalanceResult(userBalanceAfter, escrowWallet.getBalance());
	}
}