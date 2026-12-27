package com.example.flowstate.security;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/** Answers 429 to an address that has guessed too often. Not a bean, so that it runs only in the login chain. */
class LoginThrottleFilter extends OncePerRequestFilter {

	// matched the way the login filter does, so that another spelling of the path cannot slip past
	private final PathPatternRequestMatcher login = PathPatternRequestMatcher.withDefaults()
			.matcher(HttpMethod.POST, "/login");
	private final LoginThrottle throttle;

	LoginThrottleFilter(LoginThrottle throttle) {
		this.throttle = throttle;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		// behind the proxy this is the caller's address, not the proxy's
		if (login.matches(request) && !throttle.tryAttempt(request.getRemoteAddr())) {
			response.setStatus(429);
			response.setHeader("Retry-After", Long.toString(throttle.lockout().toSeconds()));
			response.setContentType("text/plain;charset=UTF-8");
			response.getWriter().write("Too many sign-in attempts. Wait a while and try again.");
			return;
		}
		chain.doFilter(request, response);
	}
}
