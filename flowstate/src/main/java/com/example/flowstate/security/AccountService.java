package com.example.flowstate.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Accounts other than the owner's. Signing up and a forgotten password are the same thing: a link sent to
 * the address, where the password is chosen. So nobody can choose the password of an address they cannot
 * read.
 */
@Service
class AccountService implements SmartInitializingSingleton {

	private static final Logger LOG = LoggerFactory.getLogger(AccountService.class);
	private static final Pattern EMAIL = Pattern.compile("[^@\\s<>,;\"]{1,64}@[^@\\s<>,;\"]{1,189}");
	private static final Duration LINK_LASTS = Duration.ofHours(1);
	private static final Duration BETWEEN_EMAILS = Duration.ofMinutes(2);
	private static final int MIN_PASSWORD = 12;
	/** bcrypt reads no more than this. */
	private static final int MAX_PASSWORD_BYTES = 72;

	private final AccountStore store;
	private final PasswordEncoder encoder;
	private final SessionRegistry sessions;
	private final OwnerProperties owner;
	private final JavaMailSender sender;
	private final String from;
	private final String publicUrl;
	private final boolean open;
	private final LegalPages legal;
	private final SecureRandom random = new SecureRandom();

	AccountService(AccountStore store, PasswordEncoder encoder, SessionRegistry sessions, OwnerProperties owner,
			ObjectProvider<JavaMailSender> sender, @Value("${spring.mail.host:}") String host,
			@Value("${flowstate.mail.from:}") String from, @Value("${flowstate.public-url}") String publicUrl,
			@Value("${flowstate.signup.open}") boolean open, LegalPages legal) {
		this.legal = legal;
		this.store = store;
		this.encoder = encoder;
		this.sessions = sessions;
		this.owner = owner;
		this.sender = host.isBlank() || from.isBlank() ? null : sender.getIfAvailable();
		this.from = from;
		this.publicUrl = publicUrl.strip().replaceAll("/+$", "");
		this.open = open;
	}

	@Override
	public void afterSingletonsInstantiated() {
		store.keepOwner(owner.username());
		if (!open) {
			return;
		}
		legal.requireFilledIn();
		if (sender == null) {
			throw new IllegalStateException(
					"FLOWSTATE_SIGNUP_OPEN needs FLOWSTATE_SMTP_HOST and FLOWSTATE_MAIL_FROM to be set");
		}
	}

	boolean signupOpen() {
		return open;
	}

	boolean canEmail() {
		return sender != null;
	}

	boolean isOwner(String login) {
		return owner.username().equals(login);
	}

	static String normalize(String email) {
		return email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
	}

	/**
	 * Sends a link to choose a password: to anyone while sign-up is open, otherwise only to who has an
	 * account. Says nothing about which it was, and does not wait for the mail server.
	 */
	void sendLink(String typed, boolean signingUp) {
		var email = normalize(typed);
		if (sender == null || !EMAIL.matcher(email).matches() || email.equalsIgnoreCase(owner.username())
				|| !(signingUp && open || store.passwordHash(email).isPresent())) {
			return;
		}
		var bytes = new byte[32];
		random.nextBytes(bytes);
		var token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		if (store.addToken(hash(token), email, LINK_LASTS, BETWEEN_EMAILS)) {
			Thread.startVirtualThread(() -> send(email, token));
		}
	}

	/**
	 * @return false if the link cannot be used
	 * @throws IllegalArgumentException if the password will not do, leaving the link usable
	 */
	@Transactional
	boolean choosePassword(String token, String password) {
		if (password == null || password.length() < MIN_PASSWORD
				|| password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
			throw new IllegalArgumentException("use at least " + MIN_PASSWORD + " characters, and at most "
					+ MAX_PASSWORD_BYTES);
		}
		var email = store.useToken(hash(token)).orElse(null);
		if (email == null || !open && store.passwordHash(email).isEmpty()) {
			return false;
		}
		store.setPassword(email, encoder.encode(password));
		signOutEverywhere(email);
		return true;
	}

	/** @return false if the password is wrong, or the account is the owner's */
	@Transactional
	boolean delete(String login, String password) {
		var hash = store.passwordHash(login).orElse(null);
		if (hash == null || password == null || !encoder.matches(password, hash)) {
			return false;
		}
		store.delete(login);
		signOutEverywhere(login);
		return true;
	}

	List<AccountStore.Listed> others() {
		return store.others();
	}

	/** A suspended account cannot sign in, take events or run anything. Nothing of it is deleted. */
	@Transactional
	void suspend(String login, boolean suspended) {
		store.suspend(login, suspended);
		if (suspended) {
			signOutEverywhere(login);
		}
	}

	private void signOutEverywhere(String login) {
		var principal = new User(login, "", List.of());
		sessions.getAllSessions(principal, false).forEach(session -> session.expireNow());
	}

	private void send(String email, String token) {
		try {
			var message = sender.createMimeMessage();
			var helper = new MimeMessageHelper(message, "UTF-8");
			helper.setFrom(from);
			helper.setTo(email);
			helper.setSubject("Flowstate: choose your password");
			helper.setText("""
					Open this to choose a password for your Flowstate account. It works once, for an hour.

					%s/password?token=%s

					If you didn't ask for it, you can ignore this email.
					""".formatted(publicUrl, token));
			sender.send(message);
		}
		catch (Exception e) {
			LOG.warn("could not send an account email: {}", e.getClass().getSimpleName());
		}
	}

	private static byte[] hash(String token) {
		try {
			return MessageDigest.getInstance("SHA-256")
					.digest(String.valueOf(token).getBytes(StandardCharsets.UTF_8));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 is unavailable", e);
		}
	}
}
