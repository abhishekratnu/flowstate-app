package com.example.flowstate.connector;

import java.util.List;
import java.util.Map;

import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

/** How the owner's account at an app is connected. */
public sealed interface Auth {

	/** The only places the credentials may be sent, such as {@code https://api.example.com}. */
	List<String> hosts();

	/**
	 * The authorization code flow, always with PKCE. The client ID, and the secret if there is one, come from
	 * the environment.
	 *
	 * @param parameters sent along to the login page, for apps that want more than the standard
	 * @param clientAuthentication how the app expects the client secret, or none for a public client
	 * @param tokenType what the app calls a token that is sent as a bearer token
	 */
	record OAuth2(String authorizeUrl, String tokenUrl, List<String> scopes, List<String> hosts,
			Map<String, String> parameters, ClientAuthenticationMethod clientAuthentication, String tokenType)
			implements Auth {

		/** For an app that calls its access tokens what the standard does. */
		public OAuth2(String authorizeUrl, String tokenUrl, List<String> scopes, List<String> hosts,
				Map<String, String> parameters, ClientAuthenticationMethod clientAuthentication) {
			this(authorizeUrl, tokenUrl, scopes, hosts, parameters, clientAuthentication, "Bearer");
		}

		/** Whether there is a client secret at all. An app registered as public has none. */
		public boolean needsSecret() {
			return !ClientAuthenticationMethod.NONE.equals(clientAuthentication);
		}
	}

	/**
	 * A key the owner copies from the app.
	 *
	 * @param hosts empty if the owner says where the key goes, and in which header
	 * @param prefix written before the key, such as "Bearer "
	 */
	record ApiKey(List<String> hosts, String header, String prefix) implements Auth {
	}
}
