package com.fintech.walletservice.merchant.api;

import com.fintech.walletservice.common.exception.GlobalExceptionHandler;
import com.fintech.walletservice.common.security.JwtProperties;
import com.fintech.walletservice.common.security.JwtTokenService;
import com.fintech.walletservice.common.security.SecurityConfig;
import com.fintech.walletservice.idempotency.IdempotencyFacade.IdempotencyResult;
import com.fintech.walletservice.merchant.api.dto.MerchantResponse;
import com.fintech.walletservice.merchant.internal.MerchantService;
import com.fintech.walletservice.merchant.internal.MerchantStatus;
import com.fintech.walletservice.transaction.api.AdminTransferController;
import com.fintech.walletservice.transaction.api.MerchantPaymentController;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.transaction.internal.MerchantPaymentService;
import com.fintech.walletservice.transaction.internal.TransactionStatus;
import com.fintech.walletservice.transaction.internal.TransactionType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({AdminMerchantController.class, AdminTransferController.class, MerchantPaymentController.class})
@Import({SecurityConfig.class, JwtTokenService.class, GlobalExceptionHandler.class})
@EnableConfigurationProperties(JwtProperties.class)
@TestPropertySource(properties = {
		"app.jwt.secret=9f8e7d6c5b4a3f2e1d0c9b8a7f6e5d4c3b2a1f0e9d8c7b6a5f4e3d2c1b0a9f8e",
		"app.jwt.issuer=wallet-service",
		"app.jwt.expiration-seconds=3600"
})
class AdminRbacSecurityTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JwtTokenService jwtTokenService;

	@MockitoBean
	private MerchantService merchantService;

	@MockitoBean
	private MerchantPaymentService merchantPaymentService;

	private static final String VALID_MERCHANT_JSON = """
			{
			  "merchantCode": "SWIGGY_01",
			  "businessName": "Swiggy Foods",
			  "email": "merchant@swiggy.example.com",
			  "mobileNumber": "9876543210",
			  "password": "StrongPassword123"
			}
			""";

	@Test
	void registerMerchant_WithRoleUser_Returns403Forbidden() throws Exception {
		String userToken = jwtTokenService.generateToken(42L, "user@example.com", List.of("ROLE_USER"));

		mockMvc.perform(post("/api/v1/admin/merchants")
						.header("Authorization", "Bearer " + userToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(VALID_MERCHANT_JSON))
				.andExpect(status().isForbidden());

		verifyNoInteractions(merchantService);
	}

	@Test
	void reverseTransfer_WithRoleUser_Returns403Forbidden() throws Exception {
		String userToken = jwtTokenService.generateToken(42L, "user@example.com", List.of("ROLE_USER"));

		mockMvc.perform(post("/api/v1/admin/transfers/TXN_ABC123/reverse")
						.header("Authorization", "Bearer " + userToken)
						.header("Idempotency-Key", "rev-key-1")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"reason": "Unauthorized attempt"}
								"""))
				.andExpect(status().isForbidden());

		verifyNoInteractions(merchantPaymentService);
	}

	@Test
	void refundPayment_WithRoleUser_Returns403Forbidden() throws Exception {
		String userToken = jwtTokenService.generateToken(42L, "user@example.com", List.of("ROLE_USER"));

		mockMvc.perform(post("/api/v1/payments/TXN_MP_001/refunds")
						.header("Authorization", "Bearer " + userToken)
						.header("Idempotency-Key", "ref-key-1")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"amount": 250.00, "reason": "Customer attempting direct refund"}
								"""))
				.andExpect(status().isForbidden());

		verifyNoInteractions(merchantPaymentService);
	}

	@Test
	void refundPayment_WithRoleMerchant_Returns201Created() throws Exception {
		String merchantToken = jwtTokenService.generateToken(55L, "merchant@swiggy.example.com", List.of("ROLE_MERCHANT"));

		TransactionResponse refundResp = new TransactionResponse(
				"TXN_REF_001", 15L, "SWIGGY_01", TransactionType.REFUND, TransactionStatus.SUCCESS,
				null, null, new BigDecimal("250.0000"), BigDecimal.ZERO.setScale(4),
				"INR", null, Instant.now(), Instant.now()
		);
		when(merchantPaymentService.refundMerchantPayment(eq(55L), eq(false), eq("TXN_MP_001"), eq("ref-key-1"), any()))
				.thenReturn(new IdempotencyResult<>(201, refundResp));

		mockMvc.perform(post("/api/v1/payments/TXN_MP_001/refunds")
						.header("Authorization", "Bearer " + merchantToken)
						.header("Idempotency-Key", "ref-key-1")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"amount": 250.00, "reason": "Item out of stock"}
								"""))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.type").value("REFUND"))
				.andExpect(jsonPath("$.merchantCode").value("SWIGGY_01"))
				.andExpect(jsonPath("$.parentTransactionId").value(15));
	}

	@Test
	void registerMerchant_WithRoleAdmin_Returns201Created() throws Exception {
		String adminToken = jwtTokenService.generateToken(2L, "admin@example.com", List.of("ROLE_ADMIN"));

		when(merchantService.registerMerchant(any())).thenReturn(new MerchantResponse(
				1L, 55L, 60L, "SWIGGY_01", "Swiggy Foods",
				"merchant@swiggy.example.com", MerchantStatus.ACTIVE, Instant.now()
		));

		mockMvc.perform(post("/api/v1/admin/merchants")
						.header("Authorization", "Bearer " + adminToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(VALID_MERCHANT_JSON))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.merchantCode").value("SWIGGY_01"))
				.andExpect(jsonPath("$.walletId").value(60));
	}

	@Test
	void reverseTransfer_WithRoleAdmin_Returns201Created() throws Exception {
		String adminToken = jwtTokenService.generateToken(2L, "admin@example.com", List.of("ROLE_ADMIN"));

		TransactionResponse reversalResp = new TransactionResponse(
				"TXN_REV_001", 10L, null, TransactionType.REVERSAL, TransactionStatus.SUCCESS,
				null, null, new BigDecimal("500.0000"), BigDecimal.ZERO.setScale(4),
				"INR", null, Instant.now(), Instant.now()
		);
		when(merchantPaymentService.reverseP2PTransfer(eq(2L), eq("TXN_P2P_001"), eq("rev-key-1"), any()))
				.thenReturn(new IdempotencyResult<>(201, reversalResp));

		mockMvc.perform(post("/api/v1/admin/transfers/TXN_P2P_001/reverse")
						.header("Authorization", "Bearer " + adminToken)
						.header("Idempotency-Key", "rev-key-1")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"reason": "Erroneous P2P transfer"}
								"""))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.type").value("REVERSAL"))
				.andExpect(jsonPath("$.parentTransactionId").value(10));
	}
}