package com.fintech.walletservice.merchant.internal;

import com.fintech.walletservice.common.exception.InvalidMerchantStateException;
import com.fintech.walletservice.merchant.api.dto.MerchantResponse;
import com.fintech.walletservice.user.UserFacade;
import com.fintech.walletservice.wallet.WalletFacade;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MerchantServiceTest {

	@Mock
	private MerchantRepository merchantRepository;

	@Mock
	private UserFacade userFacade;

	@Mock
	private WalletFacade walletFacade;

	@InjectMocks
	private MerchantService merchantService;

	@Test
	void updateMerchantStatus_SuspendActiveMerchant_PopulatesEmailInResponse() {
		Merchant activeMerchant = Merchant.builder()
				.id(1L)
				.userId(55L)
				.merchantCode("SWIGGY_01")
				.businessName("Swiggy Foods")
				.status(MerchantStatus.ACTIVE)
				.build();

		when(merchantRepository.findByMerchantCode("SWIGGY_01")).thenReturn(Optional.of(activeMerchant));
		when(merchantRepository.save(activeMerchant)).thenReturn(activeMerchant);
		when(walletFacade.getWalletIdByUserAndCurrency(55L, "INR")).thenReturn(60L);
		when(userFacade.getUserEmailById(55L)).thenReturn("merchant@swiggy.example.com");

		MerchantResponse response = merchantService.updateMerchantStatus("swiggy_01", MerchantStatus.SUSPENDED);

		assertEquals(MerchantStatus.SUSPENDED, response.status());
		assertEquals("merchant@swiggy.example.com", response.email());
		assertEquals(60L, response.walletId());
	}

	@Test
	void updateMerchantStatus_ReactivateClosedMerchant_Throws422DomainException() {
		Merchant closedMerchant = Merchant.builder()
				.id(1L)
				.userId(55L)
				.merchantCode("SWIGGY_01")
				.businessName("Swiggy Foods")
				.status(MerchantStatus.CLOSED)
				.build();

		when(merchantRepository.findByMerchantCode("SWIGGY_01")).thenReturn(Optional.of(closedMerchant));

		assertThrows(InvalidMerchantStateException.class, () ->
				merchantService.updateMerchantStatus("SWIGGY_01", MerchantStatus.ACTIVE)
		);

		verify(merchantRepository, never()).save(any());
		verifyNoInteractions(walletFacade, userFacade);
	}
}