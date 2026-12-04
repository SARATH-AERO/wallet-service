package com.fintech.walletservice.user.internal;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

interface UserRepository extends JpaRepository<User, Long> {

	interface UserIdStatusView {
		Long getId();
		UserStatus getStatus();
	}

	@EntityGraph(attributePaths = "roles")
	Optional<User> findByEmail(String email);

	@Query("SELECT u.id AS id, u.status AS status FROM User u WHERE u.email = :email")
	Optional<UserIdStatusView> findIdAndStatusByEmail(@Param("email") String email);

	boolean existsByEmail(String email);

	boolean existsByMobileNumber(String mobileNumber);
}