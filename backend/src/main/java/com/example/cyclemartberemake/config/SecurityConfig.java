package com.example.cyclemartberemake.config;

import com.example.cyclemartberemake.security.JwtAuthFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;

@Configuration
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {

        http
                .cors(Customizer.withDefaults())
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/api/auth/login",
                                "/api/auth/register",
                                "/api/auth/send-otp",
                                "/api/auth/resend-otp",
                                "/api/auth/verify-otp",
                                "/api/auth/forgot-password",
                                "/api/auth/reset-password",
                                "/swagger-ui/**",
                                "/v3/api-docs/**",
                                "/ws/**")
                        .permitAll()
                        .requestMatchers("OPTIONS", "/**").permitAll()
                        // Public GET endpoints
                        .requestMatchers("GET", "/api/v1/categories/**").permitAll()
                        .requestMatchers("GET", "/api/v1/posts/**").permitAll()
                        .requestMatchers("GET", "/api/auth/users/**").permitAll()
                        .requestMatchers("GET", "/api/v1/priority-packages/active").permitAll()
                        .requestMatchers("GET", "/api/v1/inspection-criteria/active").permitAll()
                        .requestMatchers("GET", "/api/v1/inspections/global-fee").permitAll()
                        .requestMatchers("GET", "/api/v1/inspections/post/*/latest-passed").permitAll()
                        // Payment endpoints - require authentication
                        .requestMatchers("POST", "/api/v1/payments/create").authenticated()
                        .requestMatchers("POST", "/api/v1/payments/*/mock").authenticated()
                        // Payment callbacks - public (verified by HMAC-SHA512 signature)
                        .requestMatchers("POST", "/api/v1/payments/sepay/ipn").permitAll()
                        .requestMatchers("GET", "/api/v1/payments/vnpay/return").permitAll()
                        .requestMatchers("POST", "/api/v1/payments/vnpay/ipn").permitAll()
                        // Admin endpoints - require ADMIN role
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        .requestMatchers("POST", "/api/v1/categories/**").hasRole("ADMIN")
                        .requestMatchers("PUT", "/api/v1/categories/**").hasRole("ADMIN")
                        .requestMatchers("DELETE", "/api/v1/categories/**").hasRole("ADMIN")
                        .requestMatchers("GET", "/api/v1/inspection-criteria").hasRole("ADMIN")
                        .requestMatchers("POST", "/api/v1/inspection-criteria/**").hasRole("ADMIN")
                        .requestMatchers("PUT", "/api/v1/inspection-criteria/**").hasRole("ADMIN")
                        .requestMatchers("DELETE", "/api/v1/inspection-criteria/**").hasRole("ADMIN")
                        .requestMatchers("GET", "/api/v1/priority-packages", "/api/v1/priority-packages/*").hasRole("ADMIN")
                        .requestMatchers("POST", "/api/v1/priority-packages/**").hasRole("ADMIN")
                        .requestMatchers("PUT", "/api/v1/priority-packages/**").hasRole("ADMIN")
                        .requestMatchers("DELETE", "/api/v1/priority-packages/**").hasRole("ADMIN")
                        .requestMatchers("POST", "/api/v1/post-priority-subscriptions/expire-expired").hasRole("ADMIN")
                        // All other endpoints require authentication
                        .anyRequest().authenticated())
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();

        configuration.setAllowedOrigins(Arrays.asList(
                "http://localhost:3000",
                "http://localhost:5173",
                "http://localhost:5174",
                "http://localhost:5175",
                "http://127.0.0.1:3000",
                "http://127.0.0.1:5173"));

        configuration.setAllowedMethods(Arrays.asList("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "HEAD"));

        configuration.setAllowedHeaders(Arrays.asList("*"));

        configuration.setAllowCredentials(true);

        configuration.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}
