package com.example.flowstate.connector;

import java.io.IOException;
import java.util.List;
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

	/** Where the browser goes to sign in, always with PKCE. */
	String signInUrl(String state, String redirectUri);

	/** Where the app is installed on an account. */
	String installUrl();

	/** The installations that belong to whoever signed in, and to no one they merely work with. */
	List<Installation> installations(String code, String state, String redirectUri) throws Refused, IOException;

	/** Checks the signature on the raw body, in constant time, before anything is read. */
	Optional<Delivery> verify(UnaryOperator<String> header, byte[] rawBody);
}
