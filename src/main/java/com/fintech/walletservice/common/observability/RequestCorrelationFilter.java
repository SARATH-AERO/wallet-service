package com.fintech.walletservice.common.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestCorrelationFilter extends OncePerRequestFilter {

	public static final String REQUEST_ID_HEADER = "X-Request-Id";
	public static final String TRACE_ID_MDC_KEY = "traceId";

	@Override
	protected void doFilterInternal(
			HttpServletRequest request,
			HttpServletResponse response,
			FilterChain filterChain
	) throws ServletException, IOException {
		String incomingRequestId = request.getHeader(REQUEST_ID_HEADER);
		String traceId = (incomingRequestId != null && !incomingRequestId.isBlank())
				? incomingRequestId.trim()
				: UUID.randomUUID().toString();

		if (traceId.length() > 64) {
			traceId = traceId.substring(0, 64);
		}

		MDC.put(TRACE_ID_MDC_KEY, traceId);
		response.setHeader(REQUEST_ID_HEADER, traceId);

		try {
			filterChain.doFilter(request, response);
		} finally {
			MDC.remove(TRACE_ID_MDC_KEY);
		}
	}
}