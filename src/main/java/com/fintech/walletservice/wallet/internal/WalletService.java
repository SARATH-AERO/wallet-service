package com.fintech.walletservice.wallet.internal;

import com.fintech.walletservice.common.cache.RedisCacheConfig;
import com.fintech.walletservice.common.exception.DuplicateResourceException;
import com.fintech.walletservice.common.exception.ResourceNotFoundException;
import com.fintech.walletservice.common.exception.WalletNotActiveException;
import com.fintech.walletservice.common.util.MoneyUtils;
import com.fintech.walletservice.wallet.WalletFacade;
import com.fintech.walletservice.wallet.api.dto.WalletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.ApplicationEventPublisher;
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
	private final ApplicationEventPublisher eventPublisher;

	@Autowired
	public WalletService(WalletRepository walletRepository, ApplicationEventPublisher eventPublisher) {
		this.walletRepository = walletRepository;
		this.eventPublisher = eventPublisher;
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
	@Cacheable(cacheNames = RedisCacheConfig.USER_WALLETS_CACHE, key = "#userId")
	public List<WalletResponse> getUserWallets(Long userId) {
		return walletRepository.findAllByUserId(userId).stream()
				.map(WalletResponse::from)
				.toList();
	}

	@Transactional(readOnly = true)
	@Cacheable(
			cacheNames = RedisCacheConfig.USER_WALLET_CURRENCY_CACHE,
			key = "#userId + ':' + #currency.toUpperCase().trim()",
			condition = "#currency != null && !#currency.isBlank()"
	)
	public WalletResponse getUserWalletByCurrency(Long userId, String currency) {
		String normalizedCurrency = normalizeCurrency(currency);
		Wallet wallet = walletRepository.findByUserIdAndCurrency(userId, normalizedCurrency)
				.orElseThrow(() -> new ResourceNotFoundException("Wallet not found for currency: " + currency));
		return WalletResponse.from(wallet);
	}

	@Override
	@Transactional(readOnly = true)
	public boolean isWalletOwnedByUser(Long walletId, Long userId) {
		return walletRepository.existsByIdAndUserId(walletId, userId);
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
		String normalizedCurrency = normalizeCurrency( currency );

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

		senderWallet.debit(scaledAmount);
		publishBalanceChanged(senderWallet);

		receiverWallet.credit(scaledAmount);
		publishBalanceChanged(receiverWallet);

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

		List<Wallet> wallets = walletRepository.findAllByIdInForUpdate(sortedIds);

		Wallet sourceWallet = wallets.stream()
				.filter(w -> w.getId().equals(sourceWalletId))
				.findFirst()
				.orElseThrow(() -> new ResourceNotFoundException("Source wallet not found: " + sourceWalletId));

		Wallet destinationWallet = wallets.stream()
				.filter(w -> w.getId().equals(destinationWalletId))
				.findFirst()
				.orElseThrow(() -> new ResourceNotFoundException("Destination wallet not found: " + destinationWalletId));

		sourceWallet.debit(scaledAmount);
		publishBalanceChanged(sourceWallet);

		destinationWallet.credit(scaledAmount);
		publishBalanceChanged(destinationWallet);

		return new WalletPairBalanceResult(
				sourceWallet.getBalance(),
				destinationWallet.getBalance()
		);
	}

	private Wallet createAndSaveWallet(Long userId, String currency) {
		String normalizedCurrency = normalizeCurrency(currency);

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

		Wallet saved = walletRepository.save(wallet);
		publishBalanceChanged(saved);
		return saved;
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
		publishBalanceChanged(wallet);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public BigDecimal settleReservedFunds(Long walletId, BigDecimal amount) {
		BigDecimal scaledAmount = validateAndScaleAmount(amount);
		Wallet wallet = walletRepository.findByIdForUpdate(walletId)
				.orElseThrow(() -> new ResourceNotFoundException("Wallet not found: " + walletId));
		BigDecimal balanceAfter = wallet.settleReservedFunds(scaledAmount);
		publishBalanceChanged(wallet);
		return balanceAfter;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void releaseReservedFunds(Long walletId, BigDecimal amount) {
		BigDecimal scaledAmount = validateAndScaleAmount(amount);
		Wallet wallet = walletRepository.findByIdForUpdate(walletId)
				.orElseThrow(() -> new ResourceNotFoundException("Wallet not found: " + walletId));
		wallet.releaseReservedFunds(scaledAmount);
		publishBalanceChanged(wallet);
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
		publishBalanceChanged(userWallet);

		escrowWallet.credit(scaledAmount);
		publishBalanceChanged(escrowWallet);

		return new WalletPairBalanceResult(userBalanceAfter, escrowWallet.getBalance());
	}

	private void publishBalanceChanged(Wallet wallet) {
		eventPublisher.publishEvent(new WalletBalanceChangedEvent(wallet.getUserId(), wallet.getCurrency()));
	}

	@Override
	@Transactional(readOnly = true)
	public Long getWalletIdByUserAndCurrency(Long userId, String currency) {
		String normalizedCurrency = normalizeCurrency(currency);
		return walletRepository.findIdAndStatusByUserIdAndCurrency(userId, normalizedCurrency)
				.map(WalletRepository.WalletIdStatusView::getId)
				.orElseThrow(() -> new ResourceNotFoundException("Wallet not found for currency: " + currency));
	}

	@Override
	@Transactional(readOnly = true)
	public Long getActiveWalletIdByUserAndCurrency(Long userId, String currency) {
		String normalizedCurrency = normalizeCurrency(currency);
		WalletRepository.WalletIdStatusView view = walletRepository
				.findIdAndStatusByUserIdAndCurrency(userId, normalizedCurrency)
				.orElseThrow(() -> new ResourceNotFoundException("Wallet not found for currency: " + currency));
		if (view.getStatus() != WalletStatus.ACTIVE) {
			throw new WalletNotActiveException("Wallet " + view.getId() + " is not ACTIVE (current: " + view.getStatus() + ")");
		}
		return view.getId();
	}

	@Override
	@Transactional(readOnly = true)
	public List<Long> getWalletIdsByUserId(Long userId) {
		return walletRepository.findIdsByUserId(userId);
	}

	private String normalizeCurrency(String currency) {
		if (currency == null || currency.isBlank()) {
			throw new IllegalArgumentException("Currency must not be null or blank");
		}
		return currency.toUpperCase().trim();
	}

}