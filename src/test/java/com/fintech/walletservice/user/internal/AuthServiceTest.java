package com.fintech.walletservice.user.internal;

import com.fintech.walletservice.common.exception.AccountBlockedException;
import com.fintech.walletservice.common.exception.DuplicateResourceException;
import com.fintech.walletservice.common.security.JwtTokenService;
import com.fintech.walletservice.user.api.dto.AuthResponse;
import com.fintech.walletservice.user.api.dto.LoginRequest;
import com.fintech.walletservice.user.api.dto.RegisterRequest;
import com.fintech.walletservice.wallet.WalletFacade;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

	@Mock
	private UserRepository userRepository;

	@Mock
	private RoleRepository roleRepository;

	@Mock
	private PasswordEncoder passwordEncoder;

	@Mock
	private JwtTokenService jwtTokenService;

	@Mock
	private WalletFacade walletFacade;

	@InjectMocks
	private AuthService authService;

	@Test
	void register_Success_AttachesDefaultRoleAndCreatesDefaultWallet() {
		RegisterRequest req = new RegisterRequest("Arjun", "arjun@example.com", "9876543210", "StrongPass123");
		Role userRole = Role.builder().id(1L).name("ROLE_USER").build();

		when(userRepository.existsByEmail("arjun@example.com")).thenReturn(false);
		when(userRepository.existsByMobileNumber("9876543210")).thenReturn(false);
		when(roleRepository.findByName("ROLE_USER")).thenReturn(Optional.of(userRole));
		when(passwordEncoder.encode("StrongPass123")).thenReturn("$2a$10$hashed");
		when(userRepository.saveAndFlush(any(User.class))).thenAnswer(inv -> {
			User u = inv.getArgument(0);
			u.setId(42L);
			return u;
		});
		when(jwtTokenService.generateToken(42L, "arjun@example.com", List.of("ROLE_USER")))
				.thenReturn("mock.jwt.token");
		when(jwtTokenService.getExpirationSeconds()).thenReturn(3600L);

		AuthResponse response = authService.register(req);

		assertEquals("mock.jwt.token", response.accessToken());
		assertEquals(42L, response.userId());

		// Verify ROLE_USER was attached to the saved user
		ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
		verify(userRepository).saveAndFlush(userCaptor.capture());
		assertTrue(userCaptor.getValue().getRoles().contains(userRole));

		// Verify default INR wallet was provisioned atomically
		verify(walletFacade, times(1)).createDefaultWallet(42L, "INR");
	}

	@Test
	void register_DuplicateEmail_ThrowsConflictAndSkipsWalletCreation() {
		RegisterRequest req = new RegisterRequest("Arjun", "arjun@example.com", "9876543210", "StrongPass123");
		when(userRepository.existsByEmail("arjun@example.com")).thenReturn(true);

		assertThrows(DuplicateResourceException.class, () -> authService.register(req));

		verify(userRepository, never()).save(any());
		verifyNoInteractions(roleRepository, walletFacade);
	}

	@Test
	void login_Success_EmbedsAttachedRolesInJwt() {
		Role userRole = Role.builder().id(1L).name("ROLE_USER").build();
		Role adminRole = Role.builder().id(2L).name("ROLE_ADMIN").build();

		User activeUser = User.builder()
				.id(42L)
				.email("arjun@example.com")
				.passwordHash("$2a$10$hashed")
				.status(UserStatus.ACTIVE)
				.roles(Set.of(userRole, adminRole))
				.build();

		when(userRepository.findByEmail("arjun@example.com")).thenReturn(Optional.of(activeUser));
		when(passwordEncoder.matches("StrongPass123", "$2a$10$hashed")).thenReturn(true);
		when(jwtTokenService.generateToken(42L, "arjun@example.com", List.of("ROLE_ADMIN", "ROLE_USER")))
				.thenReturn("admin.jwt.token");
		when(jwtTokenService.getExpirationSeconds()).thenReturn(3600L);

		AuthResponse response = authService.login(new LoginRequest("arjun@example.com", "StrongPass123"));

		assertEquals("admin.jwt.token", response.accessToken());
		verify(jwtTokenService).generateToken(42L, "arjun@example.com", List.of("ROLE_ADMIN", "ROLE_USER"));
	}

	@Test
	void login_BlockedUser_ThrowsForbidden() {
		User blockedUser = User.builder()
				.id(10L)
				.email("blocked@example.com")
				.passwordHash("$2a$10$hashed")
				.status(UserStatus.BLOCKED)
				.build();

		when(userRepository.findByEmail("blocked@example.com")).thenReturn(Optional.of(blockedUser));
		when(passwordEncoder.matches( "StrongPass123","$2a$10$hashed"  )).thenReturn( true );

		LoginRequest req = new LoginRequest("blocked@example.com", "StrongPass123");
		assertThrows(AccountBlockedException.class, () -> authService.login(req));

		verifyNoInteractions(jwtTokenService);
	}

	@Test
	void login_BlockedUserWithInvalidPassword_ThrowsBadCredentials() {
		User blockedUser = User.builder()
				.id(10L)
				.email("blocked@example.com")
				.passwordHash("$2a$10$hashed")
				.status(UserStatus.BLOCKED)
				.build();

		when(userRepository.findByEmail("blocked@example.com")).thenReturn(Optional.of(blockedUser));
		when(passwordEncoder.matches("WrongPass123", "$2a$10$hashed")).thenReturn(false);

		LoginRequest req = new LoginRequest("blocked@example.com", "WrongPass123");
		assertThrows( BadCredentialsException.class, () -> authService.login(req));

		verifyNoInteractions(jwtTokenService);
	}

	@Test
	void login_WrongPassword_ThrowsBadCredentials() {
		User activeUser = User.builder()
				.id(42L)
				.email("arjun@example.com")
				.passwordHash("$2a$10$hashed")
				.status(UserStatus.ACTIVE)
				.build();

		when(userRepository.findByEmail("arjun@example.com")).thenReturn(Optional.of(activeUser));
		when(passwordEncoder.matches("WrongPass123", "$2a$10$hashed")).thenReturn(false);

		LoginRequest req = new LoginRequest("arjun@example.com", "WrongPass123");
		assertThrows(BadCredentialsException.class, () -> authService.login(req));

		verifyNoInteractions(jwtTokenService);
	}

}
