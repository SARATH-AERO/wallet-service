package com.fintech.wallet_service.wallet.internal;

import com.fintech.wallet_service.common.exception.DuplicateResourceException;
import com.fintech.wallet_service.common.exception.ResourceNotFoundException;
import com.fintech.wallet_service.wallet.WalletFacade;
import com.fintech.wallet_service.wallet.api.dto.WalletResponse;
import org.springframework.stereotype.Service;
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

		return walletRepository.save(wallet).getId();
	}

	@Transactional
	public WalletResponse createWalletForUser(Long userId, String currency) {
		Long walletId = createDefaultWallet(userId, currency);
		Wallet wallet = walletRepository.findById(walletId)
				.orElseThrow(() -> new IllegalStateException("Newly created wallet not found"));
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
				.orElseThrow(() -> new IllegalArgumentException("Wallet not found for currency: " + currency));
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
	@Transactional
	public void lockWalletsInOrder(Long firstWalletId, Long secondWalletId) {
		if (firstWalletId.equals(secondWalletId)) {
			throw new IllegalArgumentException("Cannot lock the same wallet twice");
		}

		List<Long> sortedIds = Stream.of(firstWalletId, secondWalletId)
				.sorted()
				.toList();

		List<Wallet> lockedWallets = walletRepository.findAllByIdInForUpdate(sortedIds);
		if (lockedWallets.size() != 2) {
			throw new IllegalArgumentException("One or both wallets do not exist");
		}
	}

	@Override
	@Transactional
	public void debit(Long walletId, BigDecimal amount) {
		validatePositiveAmount(amount);

		Wallet wallet = walletRepository.findByIdForUpdate(walletId)
				.orElseThrow(() -> new IllegalArgumentException("Wallet not found: " + walletId));

		ensureWalletActive(wallet);

		BigDecimal scaledAmount = amount.setScale(4, RoundingMode.HALF_EVEN);
		if (wallet.getAvailableBalance().compareTo(scaledAmount) < 0) {
			throw new IllegalStateException("Insufficient available balance in wallet: " + walletId);
		}

		wallet.setBalance(wallet.getBalance().subtract(scaledAmount));
		walletRepository.save(wallet);
	}

	@Override
	@Transactional
	public void credit(Long walletId, BigDecimal amount) {
		validatePositiveAmount(amount);

		Wallet wallet = walletRepository.findByIdForUpdate(walletId)
				.orElseThrow(() -> new IllegalArgumentException("Wallet not found: " + walletId));

		ensureWalletActive(wallet);

		BigDecimal scaledAmount = amount.setScale(4, RoundingMode.HALF_EVEN);
		wallet.setBalance(wallet.getBalance().add(scaledAmount));
		walletRepository.save(wallet);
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
}
