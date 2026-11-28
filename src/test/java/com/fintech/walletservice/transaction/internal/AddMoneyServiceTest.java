package com.fintech.walletservice.transaction.internal;

import com.fintech.walletservice.common.exception.WalletNotActiveException;
import com.fintech.walletservice.ledger.LedgerFacade;
import com.fintech.walletservice.transaction.api.dto.AddMoneyRequest;
import com.fintech.walletservice.transaction.api.dto.GatewayWebhookRequest;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.wallet.WalletFacade;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AddMoneyServiceTest {

	@Mock
	private TransactionRepository transactionRepository;

	@Mock
	private WalletFacade walletFacade;

	@Mock
	private LedgerFacade ledgerFacade;

	@Mock
	private SimulatedPaymentGatewayClient gatewayClient;

	@Mock
	private TransactionTemplate transactionTemplate;

	private AddMoneyService addMoneyService;

	@BeforeEach
	void setUp() {
		addMoneyService = new AddMoneyService(
				transactionRepository,
				walletFacade,
				ledgerFacade,
				gatewayClient,
				transactionTemplate
		);
	}

	@Test
	@SuppressWarnings("unchecked")
	void initiateAddMoney_HappyPath_TransitionsInitiatedToPending() {
		when(transactionTemplate.execute(any())).thenAnswer(inv -> {
			TransactionCallback<?> callback = inv.getArgument(0);
			return callback.doInTransaction(null);
		});
		when(walletFacade.getActiveWalletIdByUserAndCurrency(42L, "INR")).thenReturn(10L);
		when(walletFacade.getActiveWalletIdByUserAndCurrency(1L, "INR")).thenReturn(1L);

		Transaction savedInitiated = Transaction.builder()
				.id(100L)
				.referenceId("TXN_TEST123")
				.type(TransactionType.ADD_MONEY)
				.sourceWalletId(1L)
				.destinationWalletId(10L)
				.amount(new BigDecimal("500.0000"))
				.currency("INR")
				.status(TransactionStatus.INITIATED)
				.build();

		when(transactionRepository.save(any(Transaction.class))).thenReturn(savedInitiated);
		when(transactionRepository.findById(100L)).thenReturn(Optional.of(savedInitiated));
		when(gatewayClient.initiateCharge(anyString(), eq(new BigDecimal("500.0000")), eq("INR")))
				.thenReturn(new SimulatedPaymentGatewayClient.GatewayInitResult(true, "GW_REF_999", null));

		TransactionResponse response = addMoneyService.initiateAddMoney(
				42L, new AddMoneyRequest(new BigDecimal("500.00"), "INR")
		);

		assertEquals(TransactionStatus.PENDING, response.status());
		assertEquals("GW_REF_999", response.externalGatewayRef());
		verify(transactionTemplate, times(2)).execute(any());
	}

	@Test
	void handleGatewayCallback_Success_CreditsUserAndRecordsBalancedLedger() {
		Transaction pendingTxn = Transaction.builder()
				.id(100L)
				.referenceId("TXN_TEST123")
				.type(TransactionType.ADD_MONEY)
				.sourceWalletId(1L)
				.destinationWalletId(10L)
				.amount(new BigDecimal("500.0000"))
				.currency("INR")
				.status(TransactionStatus.PENDING)
				.externalGatewayRef("GW_REF_999")
				.build();

		when(transactionRepository.findByExternalGatewayRefForUpdate("GW_REF_999"))
				.thenReturn(Optional.of(pendingTxn));
		when(walletFacade.debit(1L, new BigDecimal("500.0000")))
				.thenReturn(new BigDecimal("999999999499.0000"));
		when(walletFacade.credit(10L, new BigDecimal("500.0000")))
				.thenReturn(new BigDecimal("500.0000"));

		addMoneyService.handleGatewayCallback(new GatewayWebhookRequest("GW_REF_999", "SUCCESS", null));

		assertEquals(TransactionStatus.SUCCESS, pendingTxn.getStatus());
		verify(walletFacade).lockWalletsInOrder(1L, 10L);
		verify(walletFacade).debit(1L, new BigDecimal("500.0000"));
		verify(walletFacade).credit(10L, new BigDecimal("500.0000"));
		verify(ledgerFacade).recordDoubleEntry(
				100L,
				1L, new BigDecimal("999999999499.0000"),
				10L, new BigDecimal("500.0000"),
				new BigDecimal("500.0000"),
				"INR"
		);
	}

	@Test
	void handleGatewayCallback_DuplicateSuccessWebhook_IsIdempotentNoOp() {
		Transaction alreadySuccessTxn = Transaction.builder()
				.id(100L)
				.referenceId("TXN_TEST123")
				.type(TransactionType.ADD_MONEY)
				.sourceWalletId(1L)
				.destinationWalletId(10L)
				.amount(new BigDecimal("500.0000"))
				.currency("INR")
				.status(TransactionStatus.SUCCESS)
				.externalGatewayRef("GW_REF_999")
				.build();

		when(transactionRepository.findByExternalGatewayRefForUpdate("GW_REF_999"))
				.thenReturn(Optional.of(alreadySuccessTxn));

		addMoneyService.handleGatewayCallback(new GatewayWebhookRequest("GW_REF_999", "SUCCESS", null));

		verifyNoInteractions(walletFacade, ledgerFacade);
		verify(transactionRepository, never()).save(any());
	}

	@Test
	void handleGatewayCallback_Failed_MarksFailedWithoutTouchingWallets() {
		Transaction pendingTxn = Transaction.builder()
				.id(100L)
				.referenceId("TXN_TEST123")
				.type(TransactionType.ADD_MONEY)
				.sourceWalletId(1L)
				.destinationWalletId(10L)
				.amount(new BigDecimal("500.0000"))
				.currency("INR")
				.status(TransactionStatus.PENDING)
				.externalGatewayRef("GW_REF_999")
				.build();

		when(transactionRepository.findByExternalGatewayRefForUpdate("GW_REF_999"))
				.thenReturn(Optional.of(pendingTxn));

		addMoneyService.handleGatewayCallback(new GatewayWebhookRequest("GW_REF_999", "FAILED", "Bank declined"));

		assertEquals(TransactionStatus.FAILED, pendingTxn.getStatus());
		assertEquals("Bank declined", pendingTxn.getFailureReason());
		verifyNoInteractions(walletFacade, ledgerFacade);
		verify(transactionRepository).save(pendingTxn);
	}

	@Test
	void initiateAddMoney_FrozenWallet_FailsFastWithoutCallingGateway() {
		when(walletFacade.getActiveWalletIdByUserAndCurrency(1L, "INR")).thenReturn(1L);
		when(walletFacade.getActiveWalletIdByUserAndCurrency(42L, "INR"))
				.thenThrow(new WalletNotActiveException("Wallet 10 is not ACTIVE (current: FROZEN)"));

		assertThrows( WalletNotActiveException.class, () ->
				addMoneyService.initiateAddMoney(42L, new AddMoneyRequest(new BigDecimal("500.00"), "INR"))
		);

		verifyNoInteractions(transactionTemplate, transactionRepository, gatewayClient, ledgerFacade);
	}

	@Test
	void initiateAddMoney_UnsupportedCurrency_ThrowsBadRequestWithoutCallingGateway() {
		assertThrows(IllegalArgumentException.class, () ->
				addMoneyService.initiateAddMoney(42L, new AddMoneyRequest(new BigDecimal("500.00"), "USD"))
		);

		verifyNoInteractions(walletFacade, transactionTemplate, transactionRepository, gatewayClient, ledgerFacade);
	}

	@Test
	void initiateAddMoney_ExcessDecimalPrecision_ThrowsIllegalArgumentException() {
		assertThrows(IllegalArgumentException.class, () ->
				addMoneyService.initiateAddMoney(42L, new AddMoneyRequest(new BigDecimal("100.12345"), "INR"))
		);

		verifyNoInteractions(walletFacade, transactionTemplate, transactionRepository, gatewayClient, ledgerFacade);
	}

	@Test
	void getTransactionStatus_CallerOwnsNeitherWallet_ThrowsAccessDeniedException() {
		Transaction txn = Transaction.builder()
				.id(100L)
				.referenceId("TXN_OTHER_USER")
				.type(TransactionType.ADD_MONEY)
				.sourceWalletId(1L)
				.destinationWalletId(20L)
				.amount(new BigDecimal("500.0000"))
				.currency("INR")
				.status(TransactionStatus.PENDING)
				.build();

		when(transactionRepository.findByReferenceId("TXN_OTHER_USER")).thenReturn(Optional.of(txn));
		when(walletFacade.isWalletOwnedByUser(1L, 42L)).thenReturn(false);
		when(walletFacade.isWalletOwnedByUser(20L, 42L)).thenReturn(false);

		assertThrows( AccessDeniedException.class, () ->
				addMoneyService.getTransactionStatus(42L, "TXN_OTHER_USER")
		);
	}

	@Test
	void initiateAddMoney_FrozenWallet_RejectsBeforeCallingGateway() {
		when(walletFacade.getActiveWalletIdByUserAndCurrency(1L, "INR")).thenReturn(1L);
		when(walletFacade.getActiveWalletIdByUserAndCurrency(42L, "INR"))
				.thenThrow(new WalletNotActiveException("Wallet 10 is not ACTIVE (current: FROZEN)"));

		assertThrows(WalletNotActiveException.class, () ->
				addMoneyService.initiateAddMoney(42L, new AddMoneyRequest(new BigDecimal("500.00"), "INR"))
		);

		verifyNoInteractions(gatewayClient, transactionTemplate, transactionRepository, ledgerFacade);
	}
}