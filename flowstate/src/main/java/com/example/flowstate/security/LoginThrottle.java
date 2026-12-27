package com.example.flowstate.security;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.web.authentication.WebAuthenticationDetails;
import org.springframework.stereotype.Component;

/**
 * Slows down password guessing: after a few attempts without success, an address has to wait. Counted
 * per address, so that someone guessing does not lock the owner out. Kept in memory: a restart forgets.
 */
@Component
public class LoginThrottle {

	private record Count(int attempts, Instant since, Instant blockedUntil) {
	}

	private static final Logger LOG = LoggerFactory.getLogger(LoginThrottle.class);
	/** The oldest are forgotten beyond this, so that many addresses cannot fill the memory. */
	private static final int REMEMBERED = 10_000;

	private final Clock clock;
	private final int maxAttempts;
	private final Duration lockout;
	private final Map<String, Count> counts = new LinkedHashMap<>() {
		@Override
		protected boolean removeEldestEntry(Map.Entry<String, Count> eldest) {
			return size() > REMEMBERED;
		}
	};

	LoginThrottle(Clock clock, @Value("${flowstate.login.max-attempts}") int maxAttempts,
			@Value("${flowstate.login.lockout}") Duration lockout) {
		this.clock = clock;
		this.maxAttempts = maxAttempts;
		this.lockout = lockout;
	}

	Duration lockout() {
		return lockout;
	}

	/**
	 * Counted before the password is looked at, so that guesses sent at the same moment count too.
	 *
	 * @return false if this address has to wait
	 */
	synchronized boolean tryAttempt(String address) {
		var key = key(address);
		var now = clock.instant();
		var count = counts.get(key);
		if (count != null && count.blockedUntil() != null) {
			if (now.isBefore(count.blockedUntil())) {
				return false;
			}
			count = null;
		}
		if (count == null || now.isAfter(count.since().plus(lockout))) {
			count = new Count(0, now, null);
		}
		if (count.attempts() >= maxAttempts) {
			counts.put(key, new Count(count.attempts(), count.since(), now.plus(lockout)));
			LOG.warn("too many sign-in attempts from {}", key);
			return false;
		}
		counts.put(key, new Count(count.attempts() + 1, count.since(), null));
		return true;
	}

	synchronized void succeeded(String address) {
		counts.remove(key(address));
	}

	@EventListener
	void on(AuthenticationSuccessEvent event) {
		if (event.getAuthentication().getDetails() instanceof WebAuthenticationDetails details) {
			succeeded(details.getRemoteAddress());
		}
	}

	/** An IPv6 address stands for its /64, which usually belongs to one customer. */
	private static String key(String address) {
		if (address == null || !address.contains(":")) {
			return String.valueOf(address);
		}
		try {
			// a literal address: nothing is looked up
			var bytes = InetAddress.getByName(address).getAddress();
			Arrays.fill(bytes, 8, bytes.length, (byte) 0);
			return InetAddress.getByAddress(bytes).getHostAddress() + "/64";
		}
		catch (UnknownHostException e) {
			return address;
		}
	}
}
