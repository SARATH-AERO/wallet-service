package com.fintech.wallet_service.user.internal;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(
		name = "roles",
		uniqueConstraints = {
				@UniqueConstraint(name = "uk_roles_name", columnNames = "name")
		}
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Role {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "name", nullable = false, length = 50)
	private String name;
}
