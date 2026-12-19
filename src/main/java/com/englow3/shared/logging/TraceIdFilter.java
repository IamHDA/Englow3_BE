package com.englow3.shared.logging;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.MDC;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(TraceIdFilter.class);

    public static final String TRACE_ID = "traceId";
    private static final String REQUEST_ID_HEADER = "X-Request-ID";
    private static final Pattern SAFE_REQUEST_ID = Pattern.compile("[!-~]{1,128}");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // ------------- [1]. Reuse a safe request id or make a new one, and echo it back -------------
        String requestId = request.getHeader(REQUEST_ID_HEADER);
        MDC.put(TRACE_ID, requestId != null && SAFE_REQUEST_ID.matcher(requestId).matches() ? requestId
                : UUID.randomUUID().toString().substring(0, 8));
        long start = System.nanoTime();
        response.setHeader(REQUEST_ID_HEADER, MDC.get(TRACE_ID));
        // ------------- [2]. Run the request, then log it and clear the trace id -------------
        try {
            chain.doFilter(request, response);
        } finally {
            log.info("HTTP method={} route={} status={} durationMs={}", request.getMethod(), request.getServletPath(),
                    response.getStatus(), (System.nanoTime() - start) / 1_000_000);
            MDC.remove(TRACE_ID);
        }
    }

    public static String current() {
        return MDC.get(TRACE_ID);
    }
}
