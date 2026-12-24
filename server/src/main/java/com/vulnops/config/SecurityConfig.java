package com.vulnops.config;

import com.vulnops.common.MessageResolver;
import com.vulnops.common.RequestId;
import com.vulnops.platform.rest.WsAccessService;
import com.vulnops.platform.script.SystemPropertyService;
import com.vulnops.platform.security.auth.CustomerAddressFilter;
import com.vulnops.platform.security.auth.JwtPrincipalConverter;
import com.vulnops.platform.security.oauth.ApiLogWriter;
import com.vulnops.platform.security.oauth.ApiRateLimiter;
import com.vulnops.platform.security.oauth.IntegrationApiFilter;
import com.vulnops.tenant.TenantSite;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * 기본 보안 설정. 공개 엔드포인트는 {@link #PUBLIC_PATHS}로만 관리한다 (.claude/rules/security.md).
 *
 * <p>인증: JWT(P-04). {@code aud=tenant} 토큰은 {@code /api/v1/**}, {@code aud=platform} 토큰은 {@code
 * /api/platform/**}에서만 쓸 수 있다 ({@link JwtPrincipalConverter}).
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

  static final String[] PUBLIC_PATHS = {
    "/actuator/health",
    "/actuator/health/liveness",
    "/actuator/health/readiness",
    "/actuator/info",
    // P-04 §4: 로그인·refresh·logout (refresh·logout은 쿠키 + Origin 검사)
    "/api/v1/auth/login",
    // P-04 §11.6: 주소의 고객 이름 (DB 조회 없음)
    "/api/v1/auth/site",
    "/api/v1/auth/refresh",
    "/api/v1/auth/logout",
    // ADR-009: 로그인 전에 보여 주는 읽기 전용 내용 (고객 주소로 테넌트 결정)
    "/api/v1/public/**",
    "/api/platform/auth/login",
    // P-10 §5.3: OAuth Client Credentials 토큰 발급 (클라이언트 자격증명으로 인증)
    "/oauth/token"
  };

  @Bean
  SecurityFilterChain securityFilterChain(
      HttpSecurity http,
      JwtPrincipalConverter jwtPrincipalConverter,
      ApiRateLimiter apiRateLimiter,
      ApiLogWriter apiLogWriter,
      SystemPropertyService systemProperties,
      WsAccessService wsAccess,
      MessageResolver messages,
      TenantSite site)
      throws Exception {
    http.authorizeHttpRequests(auth ->
            auth.requestMatchers(PUBLIC_PATHS)
                .permitAll()
                // 플랫폼 운영자 전용 (P-01 §5)
                .requestMatchers("/api/platform/**")
                .hasRole("PLATFORM_OPERATOR")
                // 테넌트 사용자 전용. 운영자 토큰으로 테넌트 데이터 접근 불가
                .requestMatchers("/api/v1/**")
                .hasRole("TENANT_USER")
                .anyRequest()
                .authenticated())
        .oauth2ResourceServer(o ->
            o.jwt(j -> j.jwtAuthenticationConverter(jwtPrincipalConverter))
                .authenticationEntryPoint(new BearerTokenAuthenticationEntryPoint()))
        .cors(Customizer.withDefaults())
        // 상태 없는 토큰 API (세션·쿠키 인증 없음) → CSRF 대상 아님
        .csrf(csrf -> csrf.disable())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .httpBasic(b -> b.disable())
        .formLogin(f -> f.disable())
        .exceptionHandling(
            e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
        // P-04 §11.3: 고객 주소가 아니면 인증 전에 거부
        .addFilterBefore(
            new CustomerAddressFilter(site, messages), BearerTokenAuthenticationFilter.class)
        // P-10 §5.4~§5.6: OAuth 연계 토큰의 허용 경로·IP·rate limit·호출 로그 (인증 직후)
        .addFilterAfter(
            new IntegrationApiFilter(
                apiRateLimiter, apiLogWriter, systemProperties, wsAccess, messages),
            BearerTokenAuthenticationFilter.class);
    return http.build();
  }

  /** 비밀번호 해시: Argon2id (security.md). 해시 문자열에 파라미터가 들어 있어 이후 강도를 올려도 기존 해시를 검증할 수 있다. */
  @Bean
  PasswordEncoder passwordEncoder() {
    return Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
  }

  @Bean
  CorsConfigurationSource corsConfigurationSource(
      @Value("${vulnops.cors.allowed-origins:}") List<String> allowedOrigins) {
    List<String> origins =
        allowedOrigins.stream().map(String::trim).filter(o -> !o.isEmpty()).toList();
    if (origins.contains("*")) {
      throw new IllegalStateException("'*' is not allowed in vulnops.cors.allowed-origins");
    }
    CorsConfiguration config = new CorsConfiguration();
    config.setAllowedOrigins(origins);
    config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
    config.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept", "If-Match"));
    // refresh 쿠키 (P-04 §3). 허용 Origin 목록이 있으므로 credentials 허용이 안전하다
    config.setAllowCredentials(true);
    config.setExposedHeaders(
        List.of(
            "X-Total-Count",
            "Link",
            "ETag",
            "Location",
            "Retry-After",
            "X-RateLimit-Limit",
            "X-RateLimit-Remaining",
            "X-RateLimit-Reset",
            RequestId.HEADER));
    config.setMaxAge(3600L);
    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/**", config);
    return source;
  }
}
