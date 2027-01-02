package com.example.flowstate.connector;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;

/**
 * An app that is installed on a user's account there, and then sends all its events to one address of ours.
 * The user signs in to show which installations are theirs.
 */
public interface AppEvents {

	/** A kind of event a workflow can ask for. */
	record EventType(String id, String label) {
	}

	/** @param id the app's name for the installation; {@code account} is whose it is */
	record Installation(String id, String account) {
	}

	enum Change {
		NONE, REMOVED, SUSPENDED, RESTORED
	}

	/**
	 * An authentic request.
	 *
	 * @param installation null if it concerns none, such as a ping
	 * @param kind the kind of event
	 */
	record Delivery(String eventId, String installation, String kind, Change change) {
	}

	/** The app said no, or nothing sensible. */
	class Refused extends Exception {
		public Refused(String reason) {
			super(reason);
		}
	}

	List<EventType> events();

	/** The environment variables that still have to be set. */
	List<String> missing();

	/**
	 * Whether connecting an account is what installs the app, as with Slack. Then {@link #installedWith} says
	 * where, and the three methods after it are not used.
	 */
	default boolean installedByConnecting() {
		return false;
	}

	/**
	 * @param answer what the app sent with the token
	 * @return the installation, if whoever connected may have its events
	 */
	default Optional<Installation> installedWith(String accessToken, Map<String, Object> answer) throws IOException {
		return Optional.empty();
	}

	/** Where the browser goes to sign in, always with PKCE. */
	default String signInUrl(String state, String redirectUri) {
		throw new UnsupportedOperationException();
	}

	/** Where the app is installed on an account. */
	default String installUrl() {
		throw new UnsupportedOperationException();
	}

	/** The installations that belong to whoever signed in, and to no one they merely work with. */
	default List<Installation> installations(String code, String state, String redirectUri)
			throws Refused, IOException {
		throw new UnsupportedOperationException();
	}

	/** The reply to the app checking the address, once the signature has been checked. */
	default Optional<String> handshake(byte[] rawBody) {
		return Optional.empty();
	}

	/** Checks the signature on the raw body, in constant time, before anything is read. */
	Optional<Delivery> verify(UnaryOperator<String> header, byte[] rawBody);
}
