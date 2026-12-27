package com.example.flowstate.connection;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

import com.example.flowstate.connector.Auth;
import com.example.flowstate.connector.Connector;
import com.example.flowstate.connector.WebhookVerifier;
import com.example.flowstate.connectors.generic.GenericConnector;

/** An app called "mock", connected by OAuth2 to a {@link MockProvider}. */
@TestConfiguration(proxyBeanMethods = false)
public class MockApp {

	@Bean
	MockProvider mockProvider(@Value("${mock.port:0}") int port) {
		return new MockProvider(port);
	}

	@Bean
	Connector mockConnector(MockProvider provider, GenericConnector generic) {
		return new Connector() {
			@Override
			public String id() {
				return "mock";
			}

			@Override
			public String label() {
				return "Mock app";
			}

			@Override
			public WebhookVerifier webhookVerifier() {
				return generic.webhookVerifier();
			}

			@Override
			public Optional<Auth> auth() {
				return Optional.of(new Auth.OAuth2(provider.base() + "/authorize", provider.base() + "/token",
						List.of("read", "write"), List.of(provider.base()), Map.of("prompt", "consent"),
						ClientAuthenticationMethod.CLIENT_SECRET_BASIC));
			}
		};
	}
}
