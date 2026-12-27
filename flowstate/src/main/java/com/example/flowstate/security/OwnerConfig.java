package com.example.flowstate.security;

import java.util.regex.Pattern;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.util.StringUtils;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OwnerProperties.class)
public class OwnerConfig {

	private static final Pattern BCRYPT = Pattern.compile("\\$2[aby]\\$\\d{2}\\$[./A-Za-z0-9]{53}");

	@Bean
	PasswordEncoder passwordEncoder() {
		return new BCryptPasswordEncoder();
	}

	@Bean
	UserDetailsService ownerDetailsService(OwnerProperties owner) {
		// The messages never include the configured values: someone may paste a real password here.
		if (!StringUtils.hasText(owner.username())) {
			throw new IllegalStateException("FLOWSTATE_OWNER_USERNAME is not set");
		}
		if (owner.passwordHash() == null || !BCRYPT.matcher(owner.passwordHash()).matches()) {
			throw new IllegalStateException("FLOWSTATE_OWNER_PASSWORD_HASH is missing or is not a bcrypt hash");
		}
		return new InMemoryUserDetailsManager(
				User.withUsername(owner.username()).password(owner.passwordHash()).roles("OWNER").build());
	}
}
