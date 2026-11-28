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
	@Transactional(propagation = Propagation.MANDATORY)
	public void lockWalletsInOrder(Long firstWalletId, Long secondWalletId) {
		if (firstWalletId.equals(secondWalletId)) {
			throw new IllegalArgumentException("Cannot lock the same wallet twice");
		}

		List<Long> sortedIds = Stream.of(firstWalletId, secondWalletId)
				.sorted()
				.toList();

		List<Wallet> lockedWallets = walletRepository.findAllByIdInForUpdate(sortedIds);
		if (lockedWallets.size() != 2) {
			throw new ResourceNotFoundException("One or both wallets do not exist");
		}
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public BigDecimal debit(Long walletId, BigDecimal amount) {
		BigDecimal scaledAmount = validateAndScaleAmount(amount);

		Wallet wallet = walletRepository.findByIdForUpdate(walletId)
				.orElseThrow(() -> new ResourceNotFoundException("Wallet not found: " + walletId));

		wallet.debit(scaledAmount);
		return wallet.getBalance(); // No explicit walletRepository.save(wallet) needed — JPA dirty checking flushes it!
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public BigDecimal credit(Long walletId, BigDecimal amount) {
		BigDecimal scaledAmount = validateAndScaleAmount(amount);

		Wallet wallet = walletRepository.findByIdForUpdate(walletId)
				.orElseThrow(() -> new ResourceNotFoundException("Wallet not found: " + walletId));

		wallet.credit(scaledAmount);
		return wallet.getBalance();
	}


	private void validatePositiveAmount(BigDecimal amount) {
		if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
			throw new IllegalArgumentException("Amount must be greater than zero");
		}
	}

	private void ensureWalletActive(Wallet wallet) {
		if (wallet.getStatus() != WalletStatus.ACTIVE) {
			throw new IllegalStateException("Wallet " + wallet.getId() + " is not ACTIVE (current: " + wallet.getStatus() + ")");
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

}
