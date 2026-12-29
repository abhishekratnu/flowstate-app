package com.example.flowstate.connection;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/** What a step may ask about connections. */
public interface Accounts {

	/** For where there are none. */
	Accounts NONE = new Accounts() {
		@Override
		public Permit permit(String name) {
			throw new IllegalArgumentException("no connection called " + name);
		}

		@Override
		public Access access(String name) {
			throw new IllegalArgumentException("no connection called " + name);
		}

		@Override
		public Optional<Access> renewed(String name, Access refused) {
			return Optional.empty();
		}

		@Override
		public void lost(String name, Access refused) {
		}
	};

	/** @param origins the only places it may be used, as {@link Origins} writes them */
	record Permit(String header, List<String> origins) {
	}

	/** @throws IllegalArgumentException if there is no such connection */
	Permit permit(String name);

	/** Renewed first if it has run out. */
	Access access(String name) throws IOException, ReconnectNeeded;

	/** After the app refused this one before its time. Empty if there is no way to get another. */
	Optional<Access> renewed(String name, Access refused) throws IOException, ReconnectNeeded;

	/**
	 * The app says, in its own way, that this access is over. Marks the connection and throws, unless it has
	 * been replaced since, in which case the step can simply be tried again.
	 */
	void lost(String name, Access refused) throws ReconnectNeeded;
}
