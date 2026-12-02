package com.fintech.walletservice.transaction.internal;

import com.fintech.walletservice.common.exception.TransactionNotReadyException;
import com.fintech.walletservice.idempotency.IdempotencyFacade;
import com.fintech.walletservice.idempotency.IdempotencyFacade.IdempotencyResult;
import com.fintech.walletservice.ledger.LedgerFacade;
import com.fintech.walletservice.transaction.api.dto.GatewayWebhookRequest;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.transaction.api.dto.WithdrawalRequest;
import com.fintech.walletservice.user.UserFacade;
import com.fintech.walletservice.wallet.WalletFacade;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WithdrawalServiceTest {

	@Mock
	private TransactionRepository transactionRepository;

	@Mock
	private UserFacade userFacade;

	@Mock
	private WalletFacade walletFacade;

	@Mock
	private LedgerFacade ledgerFacade;

	@Mock
	private IdempotencyFacade idempotencyFacade;

	@Mock
	private SimulatedPaymentGatewayClient gatewayClient;

	@Mock
	private TransactionTemplate transactionTemplate;

	private WithdrawalService withdrawalService;

	@BeforeEach
	void setUp() {
		withdrawalService = new WithdrawalService(
				transactionRepository,
				userFacade,
				walletFacade,
				ledgerFacade,
				idempotencyFacade,
				gatewayClient,
				transactionTemplate
		);
	}

	@SuppressWarnings("unchecked")
	private void stubPassThroughIdempotencyAndTx() {
		when(idempotencyFacade.executeIdempotent(anyLong(), anyString(), any(), anyInt(), eq(TransactionResponse.class), any()))
				.thenAnswer(inv -> {
					int status = inv.getArgument(3);
					Supplier<TransactionResponse> action = inv.getArgument(5);
					return new IdempotencyResult<>(status, action.get());
				});
		when(transactionTemplate.execute(any())).thenAnswer(inv -> {
			TransactionCallback<?> callback = inv.getArgument(0);
			return callback.doInTransaction(null);
		});
	}

	@Test
	void reserveAndSuccessWebhook_SettlesBalancesAndPostsDoubleEntryLedger() {
		Transaction pendingTxn = Transaction.builder()
				.id(200L)
				.referenceId("TXN_WD_001")
				.type(TransactionType.WITHDRAWAL)
				.sourceWalletId(10L)
				.destinationWalletId(1L)
				.amount(new BigDecimal("3000.0000"))
				.currency("INR")
				.status(TransactionStatus.PENDING)
				.externalGatewayRef("GW_PO_001")
				.build();

		when(transactionRepository.findByExternalGatewayRefForUpdate("GW_PO_001"))
				.thenReturn(Optional.of(pendingTxn));
		when(walletFacade.settleReservedWithdrawal(10L, 1L, new BigDecimal("3000.0000")))
				.thenReturn(new WalletFacade.WalletPairBalanceResult(
						new BigDecimal("2000.0000"),
						new BigDecimal("1000000002999.0000")
				));

		withdrawalService.handleGatewayCallback(new GatewayWebhookRequest("GW_PO_001", "SUCCESS", null));

		assertEquals(TransactionStatus.SUCCESS, pendingTxn.getStatus());
		verify(walletFacade).settleReservedWithdrawal(10L, 1L, new BigDecimal("3000.0000"));
		verify(ledgerFacade).recordDoubleEntry(
				200L,
				10L, new BigDecimal("2000.0000"),
				1L, new BigDecimal("1000000002999.0000"),
				new BigDecimal("3000.0000"),
				"INR"
		);
		verify(transactionRepository).save(pendingTxn);
	}

	@Test
	void reserveAndFailedWebhook_ReleasesReservedFundsWithoutPostingLedger() {
		Transaction pendingTxn = Transaction.builder()
				.id(201L)
				.referenceId("TXN_WD_002")
				.type(TransactionType.WITHDRAWAL)
				.sourceWalletId(10L)
				.destinationWalletId(1L)
				.amount(new BigDecimal("3000.0000"))
				.currency("INR")
				.status(TransactionStatus.PENDING)
				.externalGatewayRef("GW_PO_002")
				.build();

		when(transactionRepository.findByExternalGatewayRefForUpdate("GW_PO_002"))
				.thenReturn(Optional.of(pendingTxn));

		withdrawalService.handleGatewayCallback(new GatewayWebhookRequest("GW_PO_002", "FAILED", "Invalid IFSC"));

		assertEquals(TransactionStatus.FAILED, pendingTxn.getStatus());
		assertEquals("Invalid IFSC", pendingTxn.getFailureReason());
		verify(walletFacade).releaseReservedFunds(10L, new BigDecimal("3000.0000"));
		verifyNoInteractions(ledgerFacade);
		verify(transactionRepository).save(pendingTxn);
	}

	@Test
	void duplicateFailedWebhook_IsIdempotentNoOpAndDoesNotReleaseTwice() {
		Transaction alreadyFailedTxn = Transaction.builder()
				.id(202L)
				.referenceId("TXN_WD_003")
				.type(TransactionType.WITHDRAWAL)
				.sourceWalletId(10L)
				.destinationWalletId(1L)
				.amount(new BigDecimal("3000.0000"))
				.currency("INR")
				.status(TransactionStatus.FAILED)
				.externalGatewayRef("GW_PO_003")
				.failureReason("Bank declined")
				.build();

		when(transactionRepository.findByExternalGatewayRefForUpdate("GW_PO_003"))
				.thenReturn(Optional.of(alreadyFailedTxn));

		withdrawalService.handleGatewayCallback(new GatewayWebhookRequest("GW_PO_003", "FAILED", "Bank declined"));

		verifyNoInteractions(walletFacade, ledgerFacade);
		verify(transactionRepository, never()).save(any());
	}

	@Test
	void synchronousGatewayRejection_ReleasesFundsImmediatelyAndMarksFailed() {
		stubPassThroughIdempotencyAndTx();
		when(walletFacade.getActiveWalletIdByUserAndCurrency(42L, "INR")).thenReturn(10L);
		when(walletFacade.getActiveWalletIdByUserAndCurrency(1L, "INR")).thenReturn(1L);

		Transaction savedInitiated = Transaction.builder()
				.id(203L)
				.referenceId("TXN_WD_004")
				.type(TransactionType.WITHDRAWAL)
				.sourceWalletId(10L)
				.destinationWalletId(1L)
				.amount(new BigDecimal("1500.0000"))
				.currency("INR")
				.status(TransactionStatus.INITIATED)
				.build();

		when(transactionRepository.save(any(Transaction.class))).thenReturn(savedInitiated);
		when(transactionRepository.findByIdForUpdate(203L)).thenReturn(Optional.of(savedInitiated));
		when(gatewayClient.initiatePayout(anyString(), eq(new BigDecimal("1500.0000")), eq("INR"), eq("HDFC-1234")))
				.thenReturn(new SimulatedPaymentGatewayClient.GatewayInitResult(false, null, "Account closed"));

		IdempotencyResult<TransactionResponse> result = withdrawalService.initiateWithdrawal(
				42L, "idem-sync-reject", new WithdrawalRequest(new BigDecimal("1500.00"), "INR", "HDFC-1234")
		);

		assertEquals(202, result.httpStatus());
		assertEquals(TransactionStatus.FAILED, result.body().status());
		assertEquals("Account closed", result.body().failureReason());
		verify(walletFacade).reserveFunds(10L, new BigDecimal("1500.0000"));
		verify(walletFacade).releaseReservedFunds(10L, new BigDecimal("1500.0000"));
		verifyNoInteractions(ledgerFacade);
	}

	@Test
	void gatewayTimeout_LeavesInitiatedAndKeepsFundsReserved() {
		stubPassThroughIdempotencyAndTx();
		when(walletFacade.getActiveWalletIdByUserAndCurrency(42L, "INR")).thenReturn(10L);
		when(walletFacade.getActiveWalletIdByUserAndCurrency(1L, "INR")).thenReturn(1L);

		Transaction savedInitiated = Transaction.builder()
				.id(204L)
				.referenceId("TXN_WD_005")
				.type(TransactionType.WITHDRAWAL)
				.sourceWalletId(10L)
				.destinationWalletId(1L)
				.amount(new BigDecimal("2500.0000"))
				.currency("INR")
				.status(TransactionStatus.INITIATED)
				.build();

		when(transactionRepository.save(any(Transaction.class))).thenReturn(savedInitiated);
		when(gatewayClient.initiatePayout(anyString(), eq(new BigDecimal("2500.0000")), eq("INR"), eq("HDFC-1234")))
				.thenThrow(new GatewayTimeoutException("Read timed out"));

		IdempotencyResult<TransactionResponse> result = withdrawalService.initiateWithdrawal(
				42L, "idem-timeout", new WithdrawalRequest(new BigDecimal("2500.00"), "INR", "HDFC-1234")
		);

		assertEquals(202, result.httpStatus());
		assertEquals(TransactionStatus.INITIATED, result.body().status());
		verify(walletFacade).reserveFunds(10L, new BigDecimal("2500.0000"));
		verify(walletFacade, never()).releaseReservedFunds(anyLong(), any());
		verify(transactionRepository, never()).findByIdForUpdate(anyLong());
		verifyNoInteractions(ledgerFacade);
	}

	@Test
	void webhookArrivesWhileInitiated_ThrowsTransactionNotReadyForRetry() {
		Transaction initiatedTxn = Transaction.builder()
				.id(205L)
				.referenceId("TXN_WD_006")
				.type(TransactionType.WITHDRAWAL)
				.sourceWalletId(10L)
				.destinationWalletId(1L)
				.amount(new BigDecimal("1000.0000"))
				.currency("INR")
				.status(TransactionStatus.INITIATED)
				.externalGatewayRef("GW_PO_006")
				.build();

		when(transactionRepository.findByExternalGatewayRefForUpdate("GW_PO_006"))
				.thenReturn(Optional.of(initiatedTxn));

		assertThrows( TransactionNotReadyException.class, () ->
				withdrawalService.handleGatewayCallback(new GatewayWebhookRequest("GW_PO_006", "SUCCESS", null))
		);

		verifyNoInteractions(walletFacade, ledgerFacade);
		verify(transactionRepository, never()).save(any());
	}

	@Test
	void staleReclaimAfterStepACrash_ReusesExistingReferenceIdWithoutReservingTwice() {
		stubPassThroughIdempotencyAndTx();

		Transaction committedInitiatedTxn = Transaction.builder()
				.id(206L)
				.referenceId("TXN_WD_CRASHED")
				.initiatedByUserId(42L)
				.idempotencyKey("idem-crash-recover")
				.type(TransactionType.WITHDRAWAL)
				.sourceWalletId(10L)
				.destinationWalletId(1L)
				.amount(new BigDecimal("2000.0000"))
				.currency("INR")
				.bankAccountRef("HDFC-1234")
				.status(TransactionStatus.INITIATED)
				.build();

		when(transactionRepository.findByInitiatedByUserIdAndIdempotencyKey(42L, "idem-crash-recover"))
				.thenReturn(Optional.of(committedInitiatedTxn));
		when(gatewayClient.initiatePayout("TXN_WD_CRASHED", new BigDecimal("2000.0000"), "INR", "HDFC-1234"))
				.thenReturn(new SimulatedPaymentGatewayClient.GatewayInitResult(true, "GW_PO_RECOVERED", null));
		when(transactionRepository.findByIdForUpdate(206L))
				.thenReturn(Optional.of(committedInitiatedTxn));
		when(transactionRepository.save(committedInitiatedTxn))
				.thenReturn(committedInitiatedTxn);

		IdempotencyResult<TransactionResponse> result = withdrawalService.initiateWithdrawal(
				42L, "idem-crash-recover", new WithdrawalRequest(new BigDecimal("2000.00"), "INR", "HDFC-1234")
		);

		assertEquals(202, result.httpStatus());
		assertEquals("TXN_WD_CRASHED", result.body().referenceId());
		assertEquals(TransactionStatus.PENDING, result.body().status());
		assertEquals("GW_PO_RECOVERED", result.body().externalGatewayRef());
		verify(walletFacade, never()).reserveFunds(anyLong(), any());
	}
}