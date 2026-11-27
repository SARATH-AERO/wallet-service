package com.fintech.wallet_service.wallet.api;

import com.fintech.wallet_service.common.security.JwtProperties;
import com.fintech.wallet_service.common.security.JwtTokenService;
import com.fintech.wallet_service.common.security.SecurityConfig;
import com.fintech.wallet_service.wallet.api.dto.WalletResponse;
import com.fintech.wallet_service.wallet.internal.WalletService;
import com.fintech.wallet_service.wallet.internal.WalletStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(WalletController.class)
@Import({SecurityConfig.class, JwtTokenService.class})
@EnableConfigurationProperties(JwtProperties.class)
@TestPropertySource(properties = {
		"app.jwt.secret=9f8e7d6c5b4a3f2e1d0c9b8a7f6e5d4c3b2a1f0e9d8c7b6a5f4e3d2c1b0a9f8e",
		"app.jwt.issuer=wallet-service",
		"app.jwt.expiration-seconds=3600"
})
class WalletSecuritySmokeTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JwtTokenService jwtTokenService;

	@MockitoBean
	private WalletService walletService;

	@Test
	void getMyWallets_WithoutToken_Returns401() throws Exception {
		mockMvc.perform(get("/api/v1/wallets/me"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void getMyWallets_WithValidJwt_Returns200() throws Exception {
		String validToken = jwtTokenService.generateToken(42L, "arjun@example.com", List.of("ROLE_USER"));

		WalletResponse sampleWallet = new WalletResponse(
				1L, 42L, "INR",
				new BigDecimal("2000.0000"),
				BigDecimal.ZERO.setScale(4),
				new BigDecimal("2000.0000"),
				WalletStatus.ACTIVE,
				Instant.now(),
				Instant.now()
		);
		when(walletService.getUserWallets(42L)).thenReturn(List.of(sampleWallet));

		mockMvc.perform(get("/api/v1/wallets/me")
						.header("Authorization", "Bearer " + validToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].userId").value(42))
				.andExpect(jsonPath("$[0].currency").value("INR"))
				.andExpect(jsonPath("$[0].balance").value(2000.0000));
	}
}
