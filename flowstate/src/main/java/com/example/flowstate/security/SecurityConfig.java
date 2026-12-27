package com.example.flowstate.security;

import static org.springframework.security.config.Customizer.withDefaults;

import jakarta.servlet.DispatcherType;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/** Deny by default. Webhooks authenticate by signature, not by session. */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

	private static final String HOOKS = "/hooks/**";

	/** The API answers 401 rather than sending the caller to a login page. CSRF protection stays on. */
	@Bean
	@Order(1)
	SecurityFilterChain apiFilterChain(HttpSecurity http) throws Exception {
		return http
				.securityMatcher("/api/**")
				.authorizeHttpRequests(requests -> requests.anyRequest().authenticated())
				.exceptionHandling(errors -> errors
						.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
				.requestCache(cache -> cache.disable())
				.build();
	}

	@Bean
	@Order(2)
	SecurityFilterChain securityFilterChain(HttpSecurity http, LoginThrottle throttle) throws Exception {
		return http
				.authorizeHttpRequests(requests -> requests
						// lets an error from an open path keep its status instead of becoming a login redirect
						.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
						.requestMatchers(HOOKS).permitAll()
						// says only whether the app is up, for whatever watches it
						.requestMatchers("/actuator/health").permitAll()
						.anyRequest().authenticated())
				.csrf(csrf -> csrf.ignoringRequestMatchers(HOOKS))
				.formLogin(withDefaults())
				.addFilterBefore(new LoginThrottleFilter(throttle), UsernamePasswordAuthenticationFilter.class)
				.build();
	}
}
