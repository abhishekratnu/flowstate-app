package com.example.flowstate.connection;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.endpoint.OAuth2RefreshTokenGrantRequest;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.RestClientRefreshTokenTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.DefaultMapOAuth2AccessTokenResponseConverter;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationExchange;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationResponse;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.endpoint.PkceParameterNames;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.example.flowstate.connector.Auth;

/** The conversation with an app's OAuth2 server. Spring Security speaks the protocol. */
@Component
class OAuthClient {

	/** The registration of this server with the app. */
	record Client(String app, String id, String secret, Auth.OAuth2 auth) {
	}

	/**
	 * @param refresh null if the app gave none
	 * @param answer what else the app sent with them
	 */
	record Tokens(String access, String refresh, Instant expiresAt, Map<String, Object> answer) {

		Tokens(String access, String refresh, Instant expiresAt) {
			this(access, refresh, expiresAt, Map.of());
		}
	}

	record Start(String url, String verifier) {
	}

	/** The app said no, or nothing sensible. Holds only the error's code, as the rest is not ours to trust. */
	static class Refused extends Exception {
		private final String code;

		Refused(String code) {
			super(code);
			this.code = code;
		}

		boolean isFinal() {
			return code.equals("invalid_grant");
		}
	}

	/** Spring takes a missing lifetime for one second; this remembers that it was missing. */
	private static final String HAS_LIFETIME = "flowstate_has_lifetime";
	private static final Duration TIMEOUT = Duration.ofSeconds(10);

	private final JdkClientHttpRequestFactory requests;

	OAuthClient() {
		requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
				.followRedirects(HttpClient.Redirect.NEVER)
				.connectTimeout(TIMEOUT)
				.build());
		requests.setReadTimeout(TIMEOUT);
	}

	/** Reads the token address's answers, in the words of the app they come from. */
	private RestClient http(Auth.OAuth2 auth) {
		var answers = new OAuth2AccessTokenResponseHttpMessageConverter();
		var standard = new DefaultMapOAuth2AccessTokenResponseConverter();
		answers.setAccessTokenResponseConverter(source -> {
			var read = new LinkedHashMap<String, Object>(source);
			if (auth.tokenType().equalsIgnoreCase(String.valueOf(source.get(OAuth2ParameterNames.TOKEN_TYPE)))) {
				read.put(OAuth2ParameterNames.TOKEN_TYPE, OAuth2AccessToken.TokenType.BEARER.getValue());
			}
			var response = standard.convert(read);
			var extra = new LinkedHashMap<>(response.getAdditionalParameters());
			extra.put(HAS_LIFETIME, source.get(OAuth2ParameterNames.EXPIRES_IN) != null);
			return OAuth2AccessTokenResponse.withResponse(response).additionalParameters(extra).build();
		});
		return RestClient.builder()
				.requestFactory(requests)
				.configureMessageConverters(converters -> converters
						.addCustomConverter(new FormHttpMessageConverter())
						.addCustomConverter(answers))
				.defaultStatusHandler(new OAuth2ErrorResponseErrorHandler())
				.build();
	}

	/** Where to send the browser, and what to keep until it comes back. */
	Start start(Client client, String state, String redirectUri) {
		var request = OAuth2AuthorizationRequest.authorizationCode()
				.authorizationUri(client.auth().authorizeUrl())
				.clientId(client.id())
				.redirectUri(redirectUri)
				.scopes(new LinkedHashSet<>(client.auth().scopes()))
				.state(state)
				.additionalParameters(Map.copyOf(client.auth().parameters()));
		OAuth2AuthorizationRequestCustomizers.withPkce().accept(request);
		var built = request.build();
		return new Start(built.getAuthorizationRequestUri(), built.getAttribute(PkceParameterNames.CODE_VERIFIER));
	}

	Tokens exchange(Client client, String code, String verifier, String redirectUri) throws Refused {
		var request = OAuth2AuthorizationRequest.authorizationCode()
				.authorizationUri(client.auth().authorizeUrl())
				.clientId(client.id())
				.redirectUri(redirectUri)
				.attributes(Map.of(PkceParameterNames.CODE_VERIFIER, verifier))
				.build();
		var response = OAuth2AuthorizationResponse.success(code).redirectUri(redirectUri).build();
		var grant = new OAuth2AuthorizationCodeGrantRequest(registration(client, redirectUri),
				new OAuth2AuthorizationExchange(request, response));
		var codes = new RestClientAuthorizationCodeTokenResponseClient();
		codes.setRestClient(http(client.auth()));
		return ask(() -> codes.getTokenResponse(grant), null);
	}

	Tokens refresh(Client client, Tokens old) throws Refused {
		var now = Instant.now();
		var access = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, old.access(), now.minusSeconds(2),
				now.minusSeconds(1));
		var grant = new OAuth2RefreshTokenGrantRequest(registration(client, "https://unused.invalid"), access,
				new OAuth2RefreshToken(old.refresh(), null));
		// an app that does not send a new refresh token means the old one stays good
		var refreshes = new RestClientRefreshTokenTokenResponseClient();
		refreshes.setRestClient(http(client.auth()));
		return ask(() -> refreshes.getTokenResponse(grant), old.refresh());
	}

	private static Tokens ask(Supplier<OAuth2AccessTokenResponse> question, String oldRefresh) throws Refused {
		try {
			var response = question.get();
			var refresh = response.getRefreshToken() == null ? oldRefresh : response.getRefreshToken().getTokenValue();
			var ends = Boolean.TRUE.equals(response.getAdditionalParameters().get(HAS_LIFETIME));
			return new Tokens(response.getAccessToken().getTokenValue(), refresh,
					ends ? response.getAccessToken().getExpiresAt() : null, response.getAdditionalParameters());
		}
		catch (OAuth2AuthorizationException e) {
			// no cause: it can hold the whole answer
			var code = String.valueOf(e.getError().getErrorCode());
			throw new Refused(code.matches("[a-z_]{1,64}") ? code : "unknown error");
		}
	}

	private static ClientRegistration registration(Client client, String redirectUri) {
		return ClientRegistration.withRegistrationId(client.app())
				.clientId(client.id())
				.clientSecret(client.secret())
				.clientAuthenticationMethod(client.auth().clientAuthentication())
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.redirectUri(redirectUri)
				.scope(List.copyOf(client.auth().scopes()))
				.authorizationUri(client.auth().authorizeUrl())
				.tokenUri(client.auth().tokenUrl())
				.build();
	}
}
