package com.smartomni.auth.config;

import com.smartomni.common.constant.AppConstants;
import com.smartomni.common.security.JwtAuthenticationFilter;
import com.smartomni.common.security.JsonAuthenticationEntryPoint;
import com.smartomni.common.security.JwtTokenProvider;
import com.smartomni.common.security.PublicEndpointPaths;
import com.smartomni.common.security.TokenBlacklistValidator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.beans.factory.ObjectProvider;
import com.smartomni.common.tenant.SubdomainContextFilter;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Slf4j
@Configuration
@EnableWebSecurity
@EnableMethodSecurity(prePostEnabled = true)
public class SecurityConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(); // FR-006: hash mật khẩu chuẩn BCrypt
    }

    /**
     * Bean kiểm tra Redis Blacklist: nếu key "auth:blacklist:<token>" tồn tại trong Redis
     * thì token đã bị thu hồi (sau khi Logout) và sẽ không được xác thực.
     */
    @Bean
    public TokenBlacklistValidator tokenBlacklistValidator(StringRedisTemplate stringRedisTemplate) {
        return token -> {
            boolean blacklisted = Boolean.TRUE.equals(
                    stringRedisTemplate.hasKey(AppConstants.REDIS_PREFIX_BLACKLIST + token));
            if (blacklisted) {
                log.debug("Token is blacklisted in Redis, rejecting authentication");
            }
            return blacklisted;
        };
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http,
                                           JwtTokenProvider jwtTokenProvider,
                                           TokenBlacklistValidator tokenBlacklistValidator,
                                           StringRedisTemplate stringRedisTemplate,
                                           ObjectProvider<SubdomainContextFilter> subdomainContextFilterProvider) throws Exception {
        http
            .csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(exceptions -> exceptions.authenticationEntryPoint(new JsonAuthenticationEntryPoint()))
            .addFilterBefore(
                    new JwtAuthenticationFilter(jwtTokenProvider, tokenBlacklistValidator, stringRedisTemplate,
                            subdomainContextFilterProvider.getIfAvailable()),
                    UsernamePasswordAuthenticationFilter.class)
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                .requestMatchers("/internal/auth/**").hasAnyRole("INTERNAL_SERVICE", "SUPER_ADMIN")
                .requestMatchers("/api/v1/auth/change-password").authenticated()
                .requestMatchers(PublicEndpointPaths.AUTH_SWITCH_SHOP).authenticated()
                .requestMatchers(PublicEndpointPaths.PUBLIC_AUTH_ONBOARDING_ERROR).permitAll()
                .requestMatchers("/actuator/**").permitAll()
                .requestMatchers("/api/v1/users/**").authenticated()
                .anyRequest().authenticated()
            );
        return http.build();
    }
}
