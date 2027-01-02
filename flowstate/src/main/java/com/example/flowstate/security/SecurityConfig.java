package com.example.flowstate.security;

import jakarta.servlet.DispatcherType;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.session.HttpSessionEventPublisher;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/** Deny by default. Webhooks authenticate by signature, not by session. */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

	private static final String HOOKS = "/hooks/**";

	@Bean
	SessionRegistry sessionRegistry() {
		return new SessionRegistryImpl();
	}

	/** Tells the registry when a session ends. */
	@Bean
	HttpSessionEventPublisher sessionEvents() {
		return new HttpSessionEventPublisher();
	}

	/** The API answers 401 rather than sending the caller to a login page. CSRF protection stays on. */
	@Bean
	@Order(1)
	SecurityFilterChain apiFilterChain(HttpSecurity http, SessionRegistry sessions) throws Exception {
		return http
				.securityMatcher("/api/**")
				.authorizeHttpRequests(requests -> requests.anyRequest().authenticated())
				.exceptionHandling(errors -> errors
						.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
				.requestCache(cache -> cache.disable())
				.sessionManagement(management -> management.maximumSessions(-1).sessionRegistry(sessions))
				.build();
	}

	@Bean
	@Order(2)
	SecurityFilterChain securityFilterChain(HttpSecurity http, LoginThrottle throttle, SessionRegistry sessions)
			throws Exception {
		return http
				.authorizeHttpRequests(requests -> requests
						// lets an error from an open path keep its status instead of becoming a login redirect
						.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
						.requestMatchers(HOOKS).permitAll()
						// says only whether the app is up, for whatever watches it
						.requestMatchers("/actuator/health").permitAll()
						// getting an account, or getting back into one
						.requestMatchers("/signup", "/forgot", "/password", "/terms", "/privacy").permitAll()
						.anyRequest().authenticated())
				.csrf(csrf -> csrf.ignoringRequestMatchers(HOOKS))
				.formLogin(form -> form.loginPage("/login").permitAll())
				.logout(logout -> logout.permitAll())
				// so that a changed password or a deleted account ends the sessions there are
				.sessionManagement(management -> management.maximumSessions(-1).sessionRegistry(sessions))
				.addFilterBefore(new LoginThrottleFilter(throttle), UsernamePasswordAuthenticationFilter.class)
				.build();
	}
}
