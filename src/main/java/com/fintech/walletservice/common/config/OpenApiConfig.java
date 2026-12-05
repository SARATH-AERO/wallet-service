package com.fintech.walletservice.common.config;

import com.fintech.walletservice.common.exception.ApiErrorResponse;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Map;

@Configuration
public class OpenApiConfig {

	public static final String BEARER_AUTH = "BearerAuth";
	public static final String WEBHOOK_SECRET_AUTH = "WebhookSecretAuth";

	@Bean
	public OpenAPI walletServiceOpenAPI() {
		return new OpenAPI()
				.info(new Info()
						.title("Digital Wallet & Double-Entry Ledger API")
						.version("v1")
						.description("""
								Production-grade fintech wallet service supporting multi-currency wallets,
								P2P transfers, payment gateway deposits/withdrawals, merchant payments,
								partial refunds, and admin transfer reversals with strict double-entry accounting.
								""")
						.contact(new Contact().name("Wallet Platform Engineering")))
				.components(new Components()
						.addSecuritySchemes(BEARER_AUTH, new SecurityScheme()
								.name(BEARER_AUTH)
								.type(SecurityScheme.Type.HTTP)
								.scheme("bearer")
								.bearerFormat("JWT")
								.description("JWT access token obtained from POST /api/v1/auth/login or /register"))
						.addSecuritySchemes(WEBHOOK_SECRET_AUTH, new SecurityScheme()
								.name("X-Webhook-Secret")
								.type(SecurityScheme.Type.APIKEY)
								.in(SecurityScheme.In.HEADER)
								.description("Shared secret header authenticating external payment gateway callbacks")));
	}

	@Bean
	public OpenApiCustomizer globalResponsesAndHeadersCustomizer() {
		return openApi -> {
			Map<String, Schema> errorSchemas = ModelConverters.getInstance().read(ApiErrorResponse.class);
			if (openApi.getComponents() != null) {
				errorSchemas.forEach((name, schema) -> openApi.getComponents().addSchemas(name, schema));
			}

			Schema<?> errorRef = new Schema<>().$ref("#/components/schemas/ApiErrorResponse");
			Content jsonErrorContent = new Content()
					.addMediaType("application/json", new MediaType().schema(errorRef));

			Parameter requestIdHeader = new Parameter()
					.in("header")
					.name("X-Request-Id")
					.required(false)
					.description("Optional client correlation ID (max 64 chars). Echoed in response header and error traceId.")
					.schema(new Schema<String>().type("string").maxLength(64).example("req-9f8e7d6c-1234"));

			if (openApi.getPaths() == null) {
				return;
			}

			openApi.getPaths().values().forEach(pathItem ->
					pathItem.readOperations().forEach(operation -> {
						operation.addParametersItem(requestIdHeader);
						var responses = operation.getResponses();

						// 400 applies to every endpoint (validation, malformed JSON, missing headers)
						responses.putIfAbsent("400", new ApiResponse()
								.description("Bad Request — Validation failure, invalid parameter, or missing required header")
								.content(jsonErrorContent));

						// 401 & 403 apply only to secured endpoints
						boolean isSecured = operation.getSecurity() != null && !operation.getSecurity().isEmpty();
						if (isSecured) {
							responses.putIfAbsent("401", new ApiResponse()
									.description("Unauthorized — Missing, invalid, or expired token/secret")
									.content(jsonErrorContent));
							responses.putIfAbsent("403", new ApiResponse()
									.description("Forbidden — Account blocked, wallet frozen/closed, or insufficient role permissions")
									.content(jsonErrorContent));
						}
					})
			);
		};
	}
}