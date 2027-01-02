package com.example.flowstate.connection;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Encrypts what must not be readable in the database, with AES-256-GCM and a key from the environment. */
@Component
public class Vault {

	/** Changed, moved, or locked with another key. */
	static class Unreadable extends IllegalArgumentException {
		Unreadable() {
			super("the stored credentials cannot be decrypted; was FLOWSTATE_ENCRYPTION_KEY changed? Reconnect to replace them");
		}
	}

	private static final String CIPHER = "AES/GCM/NoPadding";
	/** Written first, so that another way of encrypting can be told apart later. */
	private static final byte VERSION = 1;
	private static final int NONCE_BYTES = 12;
	private static final int TAG_BITS = 128;

	private final SecretKey key;
	private final SecureRandom random = new SecureRandom();

	Vault(@Value("${FLOWSTATE_ENCRYPTION_KEY:}") String key) {
		this.key = key.isBlank() ? null : new SecretKeySpec(decode(key.strip()), "AES");
	}

	/** The message never includes the value. */
	private static byte[] decode(String key) {
		byte[] bytes = null;
		try {
			bytes = Base64.getDecoder().decode(key);
		}
		catch (IllegalArgumentException e) {
			// reported below, without a cause that repeats part of it
		}
		if (bytes == null || bytes.length != 32) {
			throw new IllegalStateException("FLOWSTATE_ENCRYPTION_KEY must be 32 random bytes in Base64");
		}
		return bytes;
	}

	boolean isReady() {
		return key != null;
	}

	void requireReady() {
		if (key == null) {
			throw new IllegalArgumentException("connections need FLOWSTATE_ENCRYPTION_KEY to be set on the server");
		}
	}

	/** @param purpose where this belongs: it can only be opened with the same */
	public byte[] lock(String text, String purpose) {
		requireReady();
		var nonce = new byte[NONCE_BYTES];
		random.nextBytes(nonce);
		try {
			var locked = cipher(Cipher.ENCRYPT_MODE, nonce, purpose).doFinal(text.getBytes(StandardCharsets.UTF_8));
			return ByteBuffer.allocate(1 + NONCE_BYTES + locked.length).put(VERSION).put(nonce).put(locked).array();
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException("cannot encrypt", e);
		}
	}

	public String open(byte[] locked, String purpose) {
		requireReady();
		if (locked.length <= 1 + NONCE_BYTES || locked[0] != VERSION) {
			throw new Unreadable();
		}
		try {
			var nonce = Arrays.copyOfRange(locked, 1, 1 + NONCE_BYTES);
			var text = cipher(Cipher.DECRYPT_MODE, nonce, purpose)
					.doFinal(locked, 1 + NONCE_BYTES, locked.length - 1 - NONCE_BYTES);
			return new String(text, StandardCharsets.UTF_8);
		}
		catch (GeneralSecurityException e) {
			throw new Unreadable();
		}
	}

	private Cipher cipher(int mode, byte[] nonce, String purpose) throws GeneralSecurityException {
		var cipher = Cipher.getInstance(CIPHER);
		cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
		cipher.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
		return cipher;
	}
}
