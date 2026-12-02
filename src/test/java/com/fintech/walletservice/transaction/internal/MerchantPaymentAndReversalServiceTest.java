package com.fintech.walletservice.transaction.internal;

import com.fintech.walletservice.common.exception.InsufficientBalanceException;
import com.fintech.walletservice.common.exception.RefundExceedsRemainingAmountException;
import com.fintech.walletservice.idempotency.IdempotencyFacade;
import com.fintech.walletservice.idempotency.IdempotencyFacade.IdempotencyResult;
import com.fintech.walletservice.ledger.LedgerFacade;
import com.fintech.walletservice.merchant.MerchantFacade;
import com.fintech.walletservice.transaction.api.dto.RefundRequest;
import com.fintech.walletservice.transaction.api.dto.ReversalRequest;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.user.UserFacade;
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
import java.math.RoundingMode;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MerchantPaymentAndReversalServiceTest {

	@Mock
	private TransactionRepository transactionRepository;

	@Mock
	private UserFacade userFacade;

	@Mock
	private MerchantFacade merchantFacade;

	@Mock
	private WalletFacade walletFacade;

	@Mock
	private LedgerFacade ledgerFacade;

	@Mock
	private IdempotencyFacade idempotencyFacade;

	@Mock
	private TransactionTemplate transactionTemplate;

	private MerchantPaymentService service;

	@BeforeEach
	void setUp() {
		service = new MerchantPaymentService(
				transactionRepository,
				userFacade,
				merchantFacade,
				walletFacade,
				ledgerFacade,
				idempotencyFacade,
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
	void partialRefundSequence_1000_Then300_Then200_Then600RejectedWith422Exception() {
		stubPassThroughIdempotencyAndTx();

		Transaction originalPayment = Transaction.builder()
				.id(500L)
				.referenceId("TXN_MP_1000")
				.type(TransactionType.MERCHANT_PAYMENT)
				.sourceWalletId(10L)      // Customer wallet (userId = 42L)
				.destinationWalletId(20L) // Merchant wallet (userId = 99L)
				.merchantCode("SWIGGY_01")
				.amount(new BigDecimal("1000.0000"))
				.refundedAmount(BigDecimal.ZERO.setScale(4, RoundingMode.UNNECESSARY))
				.currency("INR")
				.status(TransactionStatus.SUCCESS)
				.build();

		when(transactionRepository.findByReferenceIdForUpdate("TXN_MP_1000"))
				.thenReturn(Optional.of(originalPayment));
		// Merchant user 99L owns destinationWalletId 20L
		when(walletFacade.isWalletOwnedByUser(20L, 99L)).thenReturn(true);
		when(walletFacade.executeAtomicWalletTransferByIds(eq(20L), eq(10L), any(BigDecimal.class)))
				.thenReturn(new WalletFacade.WalletPairBalanceResult(
						new BigDecimal("700.0000"),
						new BigDecimal("300.0000")
				));
		when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> {
			Transaction t = inv.getArgument(0);
			if (t.getId() != null) {
				return t;
			}
			return Transaction.builder()
					.id(501L)
					.referenceId(t.getReferenceId())
					.type(t.getType())
					.sourceWalletId(t.getSourceWalletId())
					.destinationWalletId(t.getDestinationWalletId())
					.merchantCode(t.getMerchantCode())
					.amount(t.getAmount())
					.currency(t.getCurrency())
					.status(t.getStatus())
					.parentTransactionId(t.getParentTransactionId())
					.build();
		});

		// 1. Merchant (99L) refunds ₹300 -> succeeds (refundedAmount becomes 300.0000)
		IdempotencyResult<TransactionResponse> r1 = service.refundMerchantPayment(
				99L, false, "TXN_MP_1000", "ref-1", new RefundRequest(new BigDecimal("300.00"), "Item 1 returned")
		);
		assertEquals(201, r1.httpStatus());
		assertEquals(TransactionType.REFUND, r1.body().type());
		assertEquals(500L, r1.body().parentTransactionId());
		assertEquals("SWIGGY_01", r1.body().merchantCode());
		assertEquals(0, new BigDecimal("300.0000").compareTo(originalPayment.getRefundedAmount()));

		// 2. Merchant (99L) refunds ₹200 -> succeeds (refundedAmount becomes 500.0000)
		IdempotencyResult<TransactionResponse> r2 = service.refundMerchantPayment(
				99L, false, "TXN_MP_1000", "ref-2", new RefundRequest(new BigDecimal("200.00"), "Item 2 returned")
		);
		assertEquals(201, r2.httpStatus());
		assertEquals(0, new BigDecimal("500.0000").compareTo(originalPayment.getRefundedAmount()));

		// 3. Merchant (99L) attempts ₹600 refund -> rejected (500 + 600 > 1000)
		assertThrows(RefundExceedsRemainingAmountException.class, () ->
				service.refundMerchantPayment(
						99L, false, "TXN_MP_1000", "ref-3", new RefundRequest(new BigDecimal("600.00"), "Over-refund attempt")
				)
		);
		assertEquals(0, new BigDecimal("500.0000").compareTo(originalPayment.getRefundedAmount()));
	}

	@Test
	void refundMerchantPayment_UnauthorizedCaller_ThrowsAccessDeniedException() {
		stubPassThroughIdempotencyAndTx();

		Transaction originalPayment = Transaction.builder()
				.id(500L)
				.referenceId("TXN_MP_1000")
				.type(TransactionType.MERCHANT_PAYMENT)
				.sourceWalletId(10L)      // Customer wallet (42L)
				.destinationWalletId(20L) // Merchant wallet (99L)
				.merchantCode("SWIGGY_01")
				.amount(new BigDecimal("1000.0000"))
				.refundedAmount(BigDecimal.ZERO.setScale(4, RoundingMode.UNNECESSARY))
				.currency("INR")
				.status(TransactionStatus.SUCCESS)
				.build();

		when(transactionRepository.findByReferenceIdForUpdate("TXN_MP_1000"))
				.thenReturn(Optional.of(originalPayment));
		// Another merchant (88L) does NOT own wallet 20L
		when(walletFacade.isWalletOwnedByUser(20L, 88L)).thenReturn(false);
		// Customer (42L) does NOT own merchant wallet 20L
		when(walletFacade.isWalletOwnedByUser(20L, 42L)).thenReturn(false);

		// Case A: Different merchant (88L) tries to refund merchant 99L's payment
		assertThrows(AccessDeniedException.class, () ->
				service.refundMerchantPayment(
						88L, false, "TXN_MP_1000", "unauth-merch-ref", new RefundRequest(new BigDecimal("200.00"), "Wrong merchant")
				)
		);

		// Case B: Customer (42L) tries to unilaterally pull funds back
		assertThrows(AccessDeniedException.class, () ->
				service.refundMerchantPayment(
						42L, false, "TXN_MP_1000", "unauth-cust-ref", new RefundRequest(new BigDecimal("200.00"), "Customer direct refund")
				)
		);

		assertEquals(0, BigDecimal.ZERO.compareTo(originalPayment.getRefundedAmount()));
		verify(walletFacade, never()).executeAtomicWalletTransferByIds(anyLong(), anyLong(), any());
		verifyNoInteractions(ledgerFacade);
	}

	@Test
	void refundMerchantPayment_ByAdmin_BypassesMerchantWalletOwnershipAndSucceeds() {
		stubPassThroughIdempotencyAndTx();

		Transaction originalPayment = Transaction.builder()
				.id(500L)
				.referenceId("TXN_MP_1000")
				.type(TransactionType.MERCHANT_PAYMENT)
				.sourceWalletId(10L)
				.destinationWalletId(20L)
				.merchantCode("SWIGGY_01")
				.amount(new BigDecimal("1000.0000"))
				.refundedAmount(BigDecimal.ZERO.setScale(4, RoundingMode.UNNECESSARY))
				.currency("INR")
				.status(TransactionStatus.SUCCESS)
				.build();

		when(transactionRepository.findByReferenceIdForUpdate("TXN_MP_1000"))
				.thenReturn(Optional.of(originalPayment));
		when(walletFacade.executeAtomicWalletTransferByIds(20L, 10L, new BigDecimal("400.0000")))
				.thenReturn(new WalletFacade.WalletPairBalanceResult(
						new BigDecimal("600.0000"),
						new BigDecimal("400.0000")
				));
		when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> {
			Transaction t = inv.getArgument(0);
			return (t.getId() != null) ? t : Transaction.builder()
					.id(502L)
					.referenceId(t.getReferenceId())
					.type(t.getType())
					.sourceWalletId(t.getSourceWalletId())
					.destinationWalletId(t.getDestinationWalletId())
					.merchantCode(t.getMerchantCode())
					.amount(t.getAmount())
					.currency(t.getCurrency())
					.status(t.getStatus())
					.parentTransactionId(t.getParentTransactionId())
					.build();
		});

		// Admin user (2L) passes isAdmin = true -> does not need wallet 20L ownership
		IdempotencyResult<TransactionResponse> result = service.refundMerchantPayment(
				2L, true, "TXN_MP_1000", "admin-ref-1", new RefundRequest(new BigDecimal("400.00"), "Admin dispute resolution")
		);

		assertEquals(201, result.httpStatus());
		assertEquals(0, new BigDecimal("400.0000").compareTo(originalPayment.getRefundedAmount()));
		verify(walletFacade, never()).isWalletOwnedByUser(anyLong(), anyLong());
	}

	@Test
	void reverseP2PTransfer_ReceiverSpentFunds_ThrowsInsufficientBalance422AndLeavesOriginalUnchanged() {
		stubPassThroughIdempotencyAndTx();

		Transaction p2pTxn = Transaction.builder()
				.id(700L)
				.referenceId("TXN_P2P_700")
				.type(TransactionType.P2P_TRANSFER)
				.sourceWalletId(10L)      // User A (Sender)
				.destinationWalletId(30L) // User B (Receiver)
				.amount(new BigDecimal("2500.0000"))
				.currency("INR")
				.status(TransactionStatus.SUCCESS)
				.build();

		when(transactionRepository.findByReferenceIdForUpdate("TXN_P2P_700"))
				.thenReturn(Optional.of(p2pTxn));
		when(walletFacade.executeAtomicWalletTransferByIds(30L, 10L, new BigDecimal("2500.0000")))
				.thenThrow(new InsufficientBalanceException("Insufficient available balance in wallet: 30"));

		assertThrows(InsufficientBalanceException.class, () ->
				service.reverseP2PTransfer(1L, "TXN_P2P_700", "rev-1", new ReversalRequest("Disputed transfer"))
		);

		assertEquals(TransactionStatus.SUCCESS, p2pTxn.getStatus());
		verify(transactionRepository, never()).save(any());
		verifyNoInteractions(ledgerFacade);
	}
}