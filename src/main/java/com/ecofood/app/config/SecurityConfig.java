package com.ecofood.app.config;

import com.ecofood.app.auth.security.InternalJwtAuthenticationEntryPoint;
import com.ecofood.app.auth.security.InternalJwtRequestFilter;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/** Auth and pre-login lookup endpoints stay open; everything else requires an internal access token. */
@Configuration
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

  private final InternalJwtRequestFilter internalJwtRequestFilter;
  private final InternalJwtAuthenticationEntryPoint internalJwtAuthenticationEntryPoint;

  @Bean
  public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
    http.csrf(AbstractHttpConfigurer::disable)
        .cors(cors -> cors.configurationSource(corsConfigurationSource()))
        .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            auth ->
                auth.requestMatchers(
                        // Only the exact pre-login lookups are public —
                        // everything else (tenants, enterprises, users,
                        // permissions, groups, ...) falls through to the
                        // final anyRequest().authenticated() below.
                        "/api/v1/tenants/login-info",
                        "/api/v1/tenants/domain-availability",
                        "/api/v1/tenants/root",
                        "/api/v1/auth/**",
                        "/v3/api-docs/**",
                        "/swagger-ui/**",
                        "/swagger-ui.html",
                        // needed so the /error forward isn't masked by a 401
                        "/error",
                        // the Docker Compose healthcheck hits this
                        // unauthenticated — without this it reports the
                        // container unhealthy even when the app is fine
                        "/actuator/health/**")
                    .permitAll()
                    // Bootstrap of the very first (ECO) tenant, before any
                    // account exists — TenantServiceImpl.onboardTenant rejects
                    // every other anonymous onboarding with 401.
                    .requestMatchers(HttpMethod.POST, "/api/v1/tenants")
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .exceptionHandling(a -> a.authenticationEntryPoint(internalJwtAuthenticationEntryPoint))
        .addFilterBefore(internalJwtRequestFilter, UsernamePasswordAuthenticationFilter.class);
    return http.build();
  }

  @Bean
  public CorsConfigurationSource corsConfigurationSource() {
    CorsConfiguration configuration = new CorsConfiguration();
    // local dev origins + per-tenant *.localhost subdomains, plus the real prod domain and its tenant subdomains
    configuration.setAllowedOriginPatterns(
        List.of(
            "http://localhost:3000",
            "http://localhost:5173",
            "http://*.localhost:5173",
            "https://ecofood.dpdns.org",
            "https://*.ecofood.dpdns.org"));
    configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
    configuration.setAllowedHeaders(List.of("Content-Type", "Authorization"));

    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/**", configuration);
    return source;
  }
}
