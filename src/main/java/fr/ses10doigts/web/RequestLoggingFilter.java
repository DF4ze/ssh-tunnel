package fr.ses10doigts.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Journalise les appels HTTP entrants exposés par la gateway.
 */
@Component
public class RequestLoggingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger("gateway.http");

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return !(uri.startsWith("/api/") || "/api".equals(uri) || uri.startsWith("/mcp"));
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        long startNanos = System.nanoTime();
        try {
            filterChain.doFilter(request, response);
        } finally {
            long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
            String queryString = request.getQueryString();
            String path = queryString == null || queryString.isBlank()
                    ? request.getRequestURI()
                    : request.getRequestURI() + "?" + queryString;

            log.info("{} {} -> {} ({} ms, remote={}, local={})",
                    request.getMethod(),
                    path,
                    response.getStatus(),
                    durationMs,
                    request.getRemoteAddr(),
                    request.getLocalAddr());
        }
    }
}
