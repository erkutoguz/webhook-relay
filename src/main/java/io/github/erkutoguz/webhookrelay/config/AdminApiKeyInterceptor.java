package io.github.erkutoguz.webhookrelay.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Component
public class AdminApiKeyInterceptor implements HandlerInterceptor {

    private static final String HEADER_NAME = "X-Admin-Api-Key";

    private final String configuredKey;

    public AdminApiKeyInterceptor(RelayProperties properties) {
        this.configuredKey = properties.admin().apiKey();
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        String providedKey = request.getHeader(HEADER_NAME);
        boolean valid = !configuredKey.isBlank()
                && providedKey != null
                && MessageDigest.isEqual(
                        configuredKey.getBytes(StandardCharsets.UTF_8),
                        providedKey.getBytes(StandardCharsets.UTF_8));
        if (!valid) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
        }
        return valid;
    }
}
