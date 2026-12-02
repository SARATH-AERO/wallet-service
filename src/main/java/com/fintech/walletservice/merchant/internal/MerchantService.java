package com.fintech.walletservice.merchant.internal;

import com.fintech.walletservice.common.exception.AccountBlockedException;
import com.fintech.walletservice.common.exception.DuplicateResourceException;
import com.fintech.walletservice.common.exception.ResourceNotFoundException;
import com.fintech.walletservice.merchant.MerchantFacade;
import com.fintech.walletservice.merchant.api.dto.MerchantResponse;
import com.fintech.walletservice.merchant.api.dto.RegisterMerchantRequest;
import com.fintech.walletservice.user.UserFacade;
import com.fintech.walletservice.wallet.WalletFacade;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MerchantService implements MerchantFacade {

	private static final String MERCHANT_ROLE = "ROLE_MERCHANT";
	private static final String DEFAULT_CURRENCY = "INR";

	private final MerchantRepository merchantRepository;
	private final UserFacade userFacade;
	private final WalletFacade walletFacade;

	public MerchantService(
			MerchantRepository merchantRepository,
			UserFacade userFacade,
			WalletFacade walletFacade
	) {
		this.merchantRepository = merchantRepository;
		this.userFacade = userFacade;
		this.walletFacade = walletFacade;
	}

	@Transactional
	public MerchantResponse registerMerchant(RegisterMerchantRequest request) {
		String normalizedCode = request.merchantCode().trim().toUpperCase();
		String normalizedEmail = request.email().toLowerCase().trim();

		if (merchantRepository.existsByMerchantCode(normalizedCode)) {
			throw new DuplicateResourceException("Merchant code already registered: " + normalizedCode);
		}

		Long userId = userFacade.createUserWithRole(
				request.businessName().trim(),
				normalizedEmail,
				request.mobileNumber().trim(),
				request.password(),
				MERCHANT_ROLE
		);

		Long walletId = walletFacade.createDefaultWallet(userId, DEFAULT_CURRENCY);

		Merchant merchant = Merchant.builder()
				.userId(userId)
				.merchantCode(normalizedCode)
				.businessName(request.businessName().trim())
				.status(MerchantStatus.ACTIVE)
				.build();

		Merchant savedMerchant;
		try {
			savedMerchant = merchantRepository.saveAndFlush(merchant);
		} catch (DataIntegrityViolationException ex) {
			throw new DuplicateResourceException("Merchant code already registered: " + normalizedCode);
		}

		return MerchantResponse.from(savedMerchant, walletId, normalizedEmail);
	}

	@Override
	@Transactional(readOnly = true)
	public Long getActiveMerchantWalletId(String merchantCode) {
		String normalizedCode = merchantCode.trim().toUpperCase();
		Merchant merchant = merchantRepository.findByMerchantCode(normalizedCode)
				.orElseThrow(() -> new ResourceNotFoundException("Merchant not found: " + normalizedCode));

		if (merchant.getStatus() != MerchantStatus.ACTIVE) {
			throw new AccountBlockedException("Merchant is not ACTIVE (current: " + merchant.getStatus() + ")");
		}

		userFacade.ensureUserActive(merchant.getUserId());
		return walletFacade.getActiveWalletIdByUserAndCurrency(merchant.getUserId(), DEFAULT_CURRENCY);
	}

	@Transactional
	public MerchantResponse updateMerchantStatus(String merchantCode, MerchantStatus targetStatus) {
		String normalizedCode = merchantCode.trim().toUpperCase();
		Merchant merchant = merchantRepository.findByMerchantCode(normalizedCode)
				.orElseThrow(() -> new ResourceNotFoundException("Merchant not found: " + normalizedCode));

		switch (targetStatus) {
		case ACTIVE -> merchant.activate();
		case SUSPENDED -> merchant.suspend();
		case CLOSED -> merchant.close();
		}

		Merchant saved = merchantRepository.save(merchant);
		Long walletId = walletFacade.getWalletIdByUserAndCurrency(saved.getUserId(), DEFAULT_CURRENCY);
		String email = userFacade.getUserEmailById(saved.getUserId());

		return MerchantResponse.from(saved, walletId, email);
	}
}