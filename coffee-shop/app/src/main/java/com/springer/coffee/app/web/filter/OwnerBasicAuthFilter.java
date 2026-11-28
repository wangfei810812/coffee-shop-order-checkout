package com.springer.coffee.app.web.filter;

import com.springer.coffee.owner.service.OwnerAuthenticator;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * HTTP Basic authentication restricted to /api/v1/owner/**.
 *
 * <p>Security notes: the scheme is demo-only and must be protected by TLS in any real
 * deployment. Credentials are never logged. A constant-time verifier is used for both
 * username and password.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class OwnerBasicAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(OwnerBasicAuthFilter.class);

    private final OwnerAuthenticator ownerAuthenticator;

    public OwnerBasicAuthFilter(OwnerAuthenticator ownerAuthenticator) {
        this.ownerAuthenticator = ownerAuthenticator;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/v1/owner/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        boolean authenticated = false;
        String reason = "missing_header";
        if (header != null) {
            if (header.startsWith("Basic ")) {
                try {
                    String decoded = new String(Base64.getDecoder().decode(header.substring(6)),
                            StandardCharsets.UTF_8);
                    int colon = decoded.indexOf(':');
                    if (colon > 0) {
                        authenticated = ownerAuthenticator.matches(
                                decoded.substring(0, colon), decoded.substring(colon + 1));
                        reason = authenticated ? null : "invalid_credentials";
                    } else {
                        reason = "malformed_credentials";
                    }
                } catch (IllegalArgumentException e) {
                    reason = "malformed_credentials";
                }
            } else {
                reason = "unsupported_scheme";
            }
        }
        if (!authenticated) {
            // Log only a coarse reason: never the submitted username, password or header.
            log.warn("owner_auth_failed path={} reason={}", request.getRequestURI(), reason);
            response.setHeader("WWW-Authenticate", "Basic realm=\"coffee-owner\"");
            response.setStatus(401);
            response.setContentType("application/json");
            // Never echo the submitted credentials or the Authorization header.
            response.getWriter().write(
                    "{\"code\":\"UNAUTHORIZED\",\"message\":\"Owner authentication required.\"}");
            return;
        }
        log.debug("owner_auth_succeeded path={}", request.getRequestURI());
        chain.doFilter(request, response);
    }
}
