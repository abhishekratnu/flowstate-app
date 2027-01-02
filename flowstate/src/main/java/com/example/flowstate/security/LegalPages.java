package com.example.flowstate.security;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.util.HtmlUtils;

/**
 * The terms and the privacy policy. They say what the code does, so a change to what is kept, for how long or
 * who can read it must change them too.
 */
@Controller
class LegalPages {

	private final String operator;
	private final String contact;
	private final Duration retention;

	LegalPages(@Value("${flowstate.operator.name}") String operator,
			@Value("${flowstate.contact-email}") String contact,
			@Value("${flowstate.retention}") Duration retention) {
		this.operator = operator;
		this.contact = contact;
		this.retention = retention;
	}

	/** Strangers must be told who has their data and how to reach them. */
	void requireFilledIn() {
		if (!StringUtils.hasText(operator)) {
			throw new IllegalStateException("FLOWSTATE_SIGNUP_OPEN needs FLOWSTATE_OPERATOR_NAME to be set");
		}
		if (!StringUtils.hasText(contact)) {
			throw new IllegalStateException("FLOWSTATE_SIGNUP_OPEN needs FLOWSTATE_CONTACT_EMAIL to be set");
		}
	}

	@GetMapping("/privacy")
	ResponseEntity<String> privacy() {
		var history = retention.isPositive()
				? "A finished run, and the event that started it, is deleted " + retention.toDays()
						+ " days after it ends. A run that is not finished is kept until it is."
				: "Runs and events are kept until you delete your account.";
		return AccountController.page(HttpStatus.OK, "Privacy policy", """
				<p>This Flowstate server is run by %s. Questions and requests: %s.</p>
				<h2>What is kept</h2>
				<ul>
				<li>Your email address, and a one-way hash of your password.</li>
				<li>Your workflows.</li>
				<li>The events that apps send for your workflows, and what each step received and answered. These can
				hold personal details about you or others, such as names and messages.</li>
				<li>The latest sample event of each workflow, until the workflow is deleted.</li>
				<li>Keys, tokens and secrets you save or connect, encrypted.</li>
				<li>The names of the accounts you connect, such as your GitHub user name.</li>
				</ul>
				<h2>For how long</h2>
				<p>%s If the server takes backups, copies stay in them for up to 14 days more.</p>
				<h2>Who can see it</h2>
				<p>Other users cannot see your data. The person who runs the server has access to its database and logs,
				and so could read your workflows and event data. Only encrypted keys, tokens and secrets are not
				readable there without the server's key, which that person also holds. The logs can hold workflow names
				and what your Log steps write.</p>
				<h2>Where it goes</h2>
				<p>Your data is sent where your workflows send it. Email goes through the operator's mail provider, and
				web traffic may pass through a hosting or tunnel provider. It is not sold, and there is no advertising or
				tracking. One cookie keeps you signed in.</p>
				<h2>Deleting it</h2>
				<p>Delete your account on the Account page, and your data is removed from the server. An app you installed
				elsewhere, such as on GitHub, stays installed there until you remove it there.</p>
				<p><a href="/terms">Terms</a> · <a href="/login">Sign in</a></p>
				""".formatted(operator(), contact(), history));
	}

	@GetMapping("/terms")
	ResponseEntity<String> terms() {
		return AccountController.page(HttpStatus.OK, "Terms of use", """
				<p>This Flowstate server is run by %s. By creating an account you agree to these terms.</p>
				<h2>The service</h2>
				<p>It is provided as it is, with no promise that it works, stays available or keeps your data. Events can
				be missed, and a step can run more than once. Do not rely on it for anything where that would cause
				harm, and keep your own copy of what matters. As far as the law allows, the operator is not liable for
				loss that comes from using it.</p>
				<h2>What you may not do</h2>
				<ul>
				<li>Break the law, or send spam or harmful content.</li>
				<li>Attack, probe or overload this server or any other.</li>
				<li>Connect accounts or use data that you have no right to.</li>
				</ul>
				<h2>Your account</h2>
				<p>You are responsible for your password, your workflows and what they do. There are limits on how much
				an account may use. The operator may suspend or remove an account that breaks these terms, and may change
				or close the service. You can delete your account at any time.</p>
				<h2>Changes and contact</h2>
				<p>These terms may change; continuing to use the service means you accept the new ones. Contact: %s.</p>
				<p><a href="/privacy">Privacy policy</a> · <a href="/login">Sign in</a></p>
				""".formatted(operator(), contact()));
	}

	private String operator() {
		return StringUtils.hasText(operator) ? HtmlUtils.htmlEscape(operator) : "[set FLOWSTATE_OPERATOR_NAME]";
	}

	private String contact() {
		return StringUtils.hasText(contact) ? HtmlUtils.htmlEscape(contact) : "[set FLOWSTATE_CONTACT_EMAIL]";
	}
}
