package com.staynest.api.controller;

import com.staynest.api.entity.User;
import com.staynest.api.enums.UserRole;
import com.staynest.api.exception.GlobalExceptionHandler;
import org.springframework.core.MethodParameter;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

import java.util.UUID;

/**
 * Base for standalone-MockMvc controller tests.
 *
 * <p>Standalone setup has no Spring Security context, so
 * {@code @AuthenticationPrincipal User} parameters would resolve to null
 * (and {@code @PreAuthorize} is not enforced — that layer is covered by
 * the full-context ITs). This support class installs a resolver that
 * returns the {@link #principal} field, which each test can set to a
 * user with the role it needs (several controllers branch on
 * {@code User.getAuthorities()}).
 *
 * <p>The real {@link GlobalExceptionHandler} is registered as controller
 * advice so exception-to-status mapping is exercised exactly as in
 * production.
 */
abstract class StandaloneControllerTestSupport {

    protected User principal = user(UserRole.HOST);

    protected MockMvc standalone(Object... controllers) {
        HandlerMethodArgumentResolver principalResolver = new HandlerMethodArgumentResolver() {
            @Override
            public boolean supportsParameter(MethodParameter parameter) {
                return parameter.hasParameterAnnotation(AuthenticationPrincipal.class);
            }

            @Override
            public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
                                          NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
                return principal;
            }
        };
        return MockMvcBuilders.standaloneSetup(controllers)
                .setControllerAdvice(new GlobalExceptionHandler())
                // Standalone setup does not register the Pageable resolver by
                // default in Spring 7, which @PageableDefault endpoints need.
                .setCustomArgumentResolvers(principalResolver,
                        new org.springframework.data.web.PageableHandlerMethodArgumentResolver())
                .build();
    }

    protected User user(UserRole role) {
        User u = User.builder()
                .email("principal@example.com")
                .passwordHash("hash")
                .firstName("Pat")
                .lastName("Principal")
                .role(role)
                .build();
        u.setId(UUID.randomUUID());
        return u;
    }
}
