package com.example.flowstate.connection;

/** The other app no longer lets us in. Only the owner can change that. */
public class ReconnectNeeded extends Exception {

	private final String connection;

	public ReconnectNeeded(String connection) {
		super("the connection " + connection + " needs reconnecting");
		this.connection = connection;
	}

	public String connection() {
		return connection;
	}
}
