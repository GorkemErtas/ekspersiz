package com.gorkem.vehicle_inspector.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.io.IOException;
import java.util.Collections;

@Configuration
public class LegacyClientConfig implements WebMvcConfigurer {
    // Older clients verify the echoed header before using a response.
    private static final String HEADER = "X-Workspace";

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
                                     Object handler) throws IOException {
                String path = request.getRequestURI().substring(request.getContextPath().length());
                if (path.matches("/api/v1/(workspace|business-accounts|business-members|business-invitations)(/.*)?")) {
                    response.setStatus(HttpServletResponse.SC_GONE);
                    return false;
                }
                var values = Collections.list(request.getHeaders(HEADER));
                if (values.isEmpty()) return true;
                if (values.size() != 1 || !"PERSONAL".equals(values.getFirst())) {
                    response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                    response.setContentType("application/json");
                    response.getWriter().write("{\"message\":\"Update the app to continue.\",\"validationErrors\":{\"code\":\"WORKSPACE_UNAVAILABLE\"}}");
                    return false;
                }
                response.setHeader(HEADER, "PERSONAL");
                return true;
            }
        }).addPathPatterns("/api/v1/**");
    }
}
