package com.vulnops.config;

import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * 기본 보안 설정. 공개 엔드포인트는 {@link #PUBLIC_PATHS}로만 관리한다 (.claude/rules/security.md).
 *
 * <p>인증(JWT)은 M2(P-04)에서 추가한다. 그 전까지는 공개 경로 외 모든 요청이 401이다.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

  static final String[] PUBLIC_PATHS = {
    "/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness", "/actuator/info"
  };

  @Bean
  SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
    http.authorizeHttpRequests(auth ->
            auth.requestMatchers(PUBLIC_PATHS)
                .permitAll()
                // 플랫폼 운영자 전용 (P-01 §5). 운영자 로그인은 P-04에서 연결한다.
                .requestMatchers("/api/platform/**")
                .hasRole("PLATFORM_OPERATOR")
                .anyRequest()
                .authenticated())
        .cors(Customizer.withDefaults())
        // 상태 없는 토큰 API (세션·쿠키 인증 없음) → CSRF 대상 아님
        .csrf(csrf -> csrf.disable())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .httpBasic(b -> b.disable())
        .formLogin(f -> f.disable())
        .exceptionHandling(
            e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)));
    return http.build();
  }

  /** 비밀번호 해시: Argon2id (security.md). 해시 문자열에 파라미터가 들어 있어 이후 강도를 올려도 기존 해시를 검증할 수 있다. */
  @Bean
  PasswordEncoder passwordEncoder() {
    return Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
  }

  /** 기본 생성 사용자(비밀번호 로그 출력)를 막기 위한 빈 사용자 저장소. P-04에서 교체한다. */
  @Bean
  UserDetailsService userDetailsService() {
    return new InMemoryUserDetailsManager();
  }

  @Bean
  CorsConfigurationSource corsConfigurationSource(
      @Value("${vulnops.cors.allowed-origins:}") List<String> allowedOrigins) {
    List<String> origins =
        allowedOrigins.stream().map(String::trim).filter(o -> !o.isEmpty()).toList();
    if (origins.contains("*")) {
      throw new IllegalStateException("vulnops.cors.allowed-origins에 '*'는 허용되지 않습니다.");
    }
    CorsConfiguration config = new CorsConfiguration();
    config.setAllowedOrigins(origins);
    config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
    config.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept"));
    config.setMaxAge(3600L);
    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/**", config);
    return source;
  }
}
