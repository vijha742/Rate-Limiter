package com.vikas.rate_limiter.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikas.rate_limiter.RateLimitManager;
import com.vikas.rate_limiter.dto.RateLimitDecision;
import com.vikas.rate_limiter.errorHandler.ErrorResponse;
import com.vikas.rate_limiter.service.EndpointConfigService;
import com.vikas.rate_limiter.utils.IpUtil;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.io.PrintWriter;
import java.time.LocalDateTime;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Component
@RequiredArgsConstructor
public class RateFilter extends OncePerRequestFilter {
        private final RateLimitManager manager;
        private final IpUtil ipUtility;
        private final EndpointConfigService endpointService;
        private final Counter blockedRequestsCounter;
        private final Counter allowedRequestsCounter;
        private final MeterRegistry registry;
        private final ObjectMapper objectMapper = new ObjectMapper();
        private final ConcurrentHashMap<String, Counter> endpointCounters = new ConcurrentHashMap<>();
        private final Timer requestsTimer;

        @Override
        protected boolean shouldNotFilter(HttpServletRequest request) {
                String path = request.getRequestURI();
                return path.startsWith("/actuator")
                                || path.startsWith("/swagger")
                                || path.startsWith("/v3/api-docs")
                                || path.startsWith("/api/config/v2");
        }

        private void incrementEndpointRequestsCounter(String uri, boolean allowed) {
                String tag = allowed ? "allowed" : "blocked";
                // The configured endpoint path, so a client cannot create one time
                // series per requested URL.
                String endpoint = endpointService.getEndpointPath(uri);
                if (endpoint == null) {
                        endpoint = "other";
                }
                final String endpointTag = endpoint;
                endpointCounters
                                .computeIfAbsent(
                                                endpointTag + "|" + tag,
                                                key ->
                                                                Counter.builder("ratelimiter.endpoint.requests.total")
                                                                        .description(
                                                                                "Total number of requests received per endpoint")
                                                                        .tag("endpoint", endpointTag)
                                                                        .tag("allowed", tag)
                                                                        .register(registry))
                                .increment();
        }

        @Override
        protected void doFilterInternal(
                        HttpServletRequest req, HttpServletResponse res, FilterChain filterChain)
                        throws ServletException, IOException {
                Long time = System.nanoTime();
                String ip = ipUtility.getUserIp(req);
                String endpoint = req.getRequestURI();

                log.info("Request received from IP {} for uri {}", ip, endpoint);

                RateLimitDecision decision;
                try {
                        decision = manager.evaluateRequest(ip, endpoint);
                } catch (Exception e) {
                        // The limiter runs in a filter, so the @ControllerAdvice never sees this.
                        // Fail closed with a 503 instead of a container error page.
                        log.error("Rate limiter backend unavailable, failing closed", e);
                        writeServiceUnavailable(res);
                        return;
                }

                // HACK: Headers don't seem appropriate...
                res.setHeader("X-RateLimit-Limit", String.valueOf(decision.getLimit()));
                res.setHeader("X-RateLimit-Remaining", String.valueOf(decision.getRemaining()));
                res.setHeader("X-RateLimit-ResetOn", String.valueOf(decision.getResetOn()));
                Long duration = System.nanoTime() - time;
                requestsTimer.record(duration, java.util.concurrent.TimeUnit.NANOSECONDS);
                if (decision.isAllowed()) {
                        incrementEndpointRequestsCounter(endpoint, true);
                        allowedRequestsCounter.increment();
                        filterChain.doFilter(req, res);
                } else {
                        incrementEndpointRequestsCounter(endpoint, false);
                        blockedRequestsCounter.increment();
                        res.setStatus(429);
                        res.setContentType("text/plain");
                        PrintWriter writer = res.getWriter();
                        writer.write("All requests have been exhausted. Try again later!!!");
                }
        }

        private void writeServiceUnavailable(HttpServletResponse res) throws IOException {
                ErrorResponse response = new ErrorResponse();
                response.setErrorCode(HttpStatus.SERVICE_UNAVAILABLE);
                response.setErrorType("RATE_LIMITER_UNAVAILABLE");
                response.setTimestamp(LocalDateTime.now().toString());
                response.setErrorMessage("Rate limiter is temporarily unavailable. Please retry later.");
                res.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
                res.setContentType(MediaType.APPLICATION_JSON_VALUE);
                res.getWriter().write(objectMapper.writeValueAsString(response));
        }
}
