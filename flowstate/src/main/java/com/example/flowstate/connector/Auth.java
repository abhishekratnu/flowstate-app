package com.example.flowstate.connector;

import java.util.List;
import java.util.Map;

import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

/** How the owner's account at an app is connected. */
public sealed interface Auth {

	/** The only places the credentials may be sent, such as {@code https://api.example.com}. */
	List<String> hosts();

	/**
	 * The authorization code flow, always with PKCE. The client ID and secret come from the environment.
	 *
	 * @param parameters sent along to the login page, for apps that want more than the standard
	 * @param clientAuthentication how the app expects the client secret at its token address
	 */
	record OAuth2(String authorizeUrl, String tokenUrl, List<String> scopes, List<String> hosts,
			Map<String, String> parameters, ClientAuthenticationMethod clientAuthentication) implements Auth {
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
