package com.fintech.walletservice.user.internal;

import java.util.Objects;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.Hibernate;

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

	@Override
	public boolean equals(Object o) {
		if (this == o) return true;
		// Hibernate.getClass() safely handles Hibernate lazy-loading proxies!
		if (o == null || Hibernate.getClass(this) != Hibernate.getClass(o)) return false;
		Role role = (Role) o;
		return name != null && Objects.equals(name, role.name);
	}

	@Override
	public int hashCode() {
		return Objects.hashCode(name);
	}
}
