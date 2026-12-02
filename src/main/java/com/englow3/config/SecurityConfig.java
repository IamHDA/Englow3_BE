package com.englow3.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import com.englow3.shared.error.ApiErrorResponse;
import com.englow3.shared.logging.TraceIdFilter;
import com.englow3.shared.security.SupabaseRoleConverter;
import tools.jackson.databind.ObjectMapper;

import jakarta.servlet.http.HttpServletResponse;

// Only where there is a web server to protect. The filter chain and CORS are both about HTTP requests, and a one-shot
// tool such as the pipeline importer runs without a server at all - where this would fail for want of an HttpSecurity
// rather than being skipped. The running API is always a servlet application, so nothing about it changes.
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableMethodSecurity
public class SecurityConfig {

    /**
     * The entry point and the denied handler must be declared inside oauth2ResourceServer: declared in
     * exceptionHandling they are overwritten by the resource server's own BearerTokenAuthenticationEntryPoint.
     */
    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, ObjectMapper objectMapper,
            com.englow3.user.api.UserDirectory userDirectory) throws Exception {
        http.addFilterAfter(new com.englow3.shared.security.BackOfficeRoleFilter(userDirectory, objectMapper),
                org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter.class);
        http.cors(Customizer.withDefaults()).csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info", "/v3/api-docs/**",
                                "/swagger-ui/**", "/swagger-ui.html")
                        .permitAll()
                        // The pricing page's data: public by design, and it names no one
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/plans").permitAll()
                        .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/billing/webhooks/payos")
                        .permitAll()
                        // The chat socket: the HTTP layer lets the handshake through, and
                        // ChatSocketHandshakeInterceptor accepts it only with a valid single-use ticket (browser)
                        // or an already-authenticated Bearer token of a learner (mobile). A Bearer token that is
                        // not valid is still refused with 401 by its filter.
                        .requestMatchers("/ws/chat").permitAll()
                        .requestMatchers("/actuator/startup", "/actuator/metrics", "/actuator/metrics/**")
                        .hasRole("ADMIN")
                        // A second gate behind each admin controller's @PreAuthorize: a controller added under
                        // /api/admin without one is closed to learners rather than open to every signed-in user.
                        .requestMatchers("/api/admin/**").hasAnyRole("STAFF", "ADMIN").anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt -> jwt.jwtAuthenticationConverter(roleConverter()))
                        .authenticationEntryPoint((request, response, ex) -> writeError(objectMapper, response,
                                HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "A valid access token is required"))
                        .accessDeniedHandler((request, response, ex) -> writeError(objectMapper, response,
                                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "You are not allowed to perform this action")));
        return http.build();
    }

    /**
     * What makes {@code @PreAuthorize("hasRole('ADMIN')")} work: without a converter the JWT yields no authority and
     * every role check refuses. The role is read from {@code app_metadata}, so no endpoint pays a database lookup to
     * find out who may call it.
     */
    private static JwtAuthenticationConverter roleConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(new SupabaseRoleConverter());
        return converter;
    }

    /** Errors raised in the filter chain never reach GlobalExceptionHandler, so the shape is written by hand here. */
    private static void writeError(ObjectMapper objectMapper, HttpServletResponse response, HttpStatus status,
            String code, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), ApiErrorResponse.of(code, message, TraceIdFilter.current()));
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(@Value("${app.cors.allowed-origins}") List<String> allowedOrigins) {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(allowedOrigins);
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "Last-Event-ID"));
        configuration.setMaxAge(Duration.ofHours(1));

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}
