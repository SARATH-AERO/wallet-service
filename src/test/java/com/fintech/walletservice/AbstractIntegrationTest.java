package com.fintech.walletservice;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(properties = {
		"spring.docker.compose.enabled=false",
		"app.reconciliation.initial-delay-ms=3600000",
		"app.reconciliation.fixed-delay-ms=3600000",
		"app.idempotency.cleanup-initial-delay-ms=3600000"
})
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

	@ServiceConnection
	static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse("mysql:8.0"));

	static {
		MYSQL.start();
	}
}