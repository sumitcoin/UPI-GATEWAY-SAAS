package com.upigateway;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;

@Configuration
class PortalSecurity {
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    UserDetailsService portalUsers(PortalAccounts accounts) {
        return email -> accounts.find(email)
            .map(account -> User.withUsername(account.email()).password(account.passwordHash())
                .roles(account.role()).disabled(!account.status().equals("ACTIVE")).build())
            .orElseThrow(() -> new UsernameNotFoundException("Account unavailable"));
    }

    @Bean
    @Order(1)
    SecurityFilterChain portalChain(HttpSecurity http) throws Exception {
        return http.securityMatcher("/api/portal/**")
            .authorizeHttpRequests(access -> access
                .requestMatchers("/api/portal/csrf", "/api/portal/register", "/api/portal/login").permitAll()
                .requestMatchers("/api/portal/admin/**").hasRole("ADMIN")
                .requestMatchers("/api/portal/billing/**").hasRole("MERCHANT")
                .requestMatchers("/api/portal/live/**").hasRole("MERCHANT")
                .anyRequest().authenticated())
            .exceptionHandling(errors -> errors.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
            .requestCache(cache -> cache.disable())
            .formLogin(form -> form.loginProcessingUrl("/api/portal/login")
                .usernameParameter("email")
                .successHandler((request, response, authentication) -> response.setStatus(204))
                .failureHandler((request, response, exception) -> response.setStatus(401)))
            .logout(logout -> logout.logoutUrl("/api/portal/logout")
                .logoutSuccessHandler((request, response, authentication) -> response.setStatus(204)))
            .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain gatewayChain(HttpSecurity http) throws Exception {
        return http.authorizeHttpRequests(access -> access.anyRequest().permitAll())
            .csrf(csrf -> csrf.ignoringRequestMatchers("/api/v1/**", "/api/sandbox/**", "/api/live/pay/**"))
            .build();
    }
}
