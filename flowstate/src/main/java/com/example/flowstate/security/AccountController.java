package com.example.flowstate.security;

import java.security.Principal;
import java.time.Clock;
import java.time.Duration;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.util.HtmlUtils;

/** The pages for signing in and for accounts, plain HTML that needs no script. */
@Controller
class AccountController {

	private static final String CHECK_EMAIL = "<p>Check your email. If the address can be used, a link is on its way.</p>";

	private final AccountService accounts;
	/** Its own count, so that asking for emails does not use up attempts at signing in. */
	private final LoginThrottle throttle;

	AccountController(AccountService accounts, Clock clock, @Value("${flowstate.login.max-attempts}") int attempts,
			@Value("${flowstate.login.lockout}") Duration lockout) {
		this.accounts = accounts;
		this.throttle = new LoginThrottle(clock, attempts, lockout);
	}

	@GetMapping("/login")
	ResponseEntity<String> login(HttpServletRequest request) {
		var note = request.getParameter("error") != null ? "<p>That did not match. Try again.</p>"
				: request.getParameter("logout") != null ? "<p>You are signed out.</p>" : "";
		var links = (accounts.signupOpen() ? "<p><a href=\"/signup\">Create an account</a></p>" : "")
				+ (accounts.canEmail() ? "<p><a href=\"/forgot\">Forgot your password?</a></p>" : "")
				+ "<p><a href=\"/terms\">Terms</a> · <a href=\"/privacy\">Privacy</a></p>";
		return page(HttpStatus.OK, "Sign in", note + form(request, "/login", "Sign in",
				field("username", "Email or username", "text", "username")
						+ field("password", "Password", "password", "current-password")) + links);
	}

	@GetMapping("/signup")
	ResponseEntity<String> signup(HttpServletRequest request) {
		return accounts.signupOpen() ? page(HttpStatus.OK, "Create an account", signupForm(request)) : missing();
	}

	@PostMapping("/signup")
	ResponseEntity<String> signup(HttpServletRequest request, @RequestParam String email,
			@RequestParam(required = false) String agree) {
		if (!accounts.signupOpen()) {
			return missing();
		}
		if (agree == null) {
			return page(HttpStatus.BAD_REQUEST, "Create an account",
					"<p>Tick the box to agree before creating an account.</p>" + signupForm(request));
		}
		return send(request, email, true);
	}

	@GetMapping("/forgot")
	ResponseEntity<String> forgot(HttpServletRequest request) {
		return accounts.canEmail() ? askFor(request, "/forgot", "Reset your password") : missing();
	}

	@PostMapping("/forgot")
	ResponseEntity<String> forgot(HttpServletRequest request, @RequestParam String email) {
		return send(request, email, false);
	}

	/** Only shows the form: mail scanners open links, so opening one must not use it up. */
	@GetMapping("/password")
	ResponseEntity<String> password(HttpServletRequest request, @RequestParam String token) {
		return page(HttpStatus.OK, "Choose a password", passwordForm(request, token));
	}

	@PostMapping("/password")
	ResponseEntity<String> password(HttpServletRequest request, @RequestParam String token,
			@RequestParam String password) {
		if (!throttle.tryAttempt(request.getRemoteAddr())) {
			return tooMany();
		}
		try {
			return accounts.choosePassword(token, password)
					? page(HttpStatus.OK, "Password saved", "<p><a href=\"/login\">Sign in</a></p>")
					: page(HttpStatus.BAD_REQUEST, "That link cannot be used",
							"<p>It may have expired or been used. <a href=\"/login\">Back to sign in</a></p>");
		}
		catch (IllegalArgumentException e) {
			return page(HttpStatus.BAD_REQUEST, "Choose a password",
					"<p>" + HtmlUtils.htmlEscape(e.getMessage()) + "</p>" + passwordForm(request, token));
		}
	}

	@GetMapping("/account")
	ResponseEntity<String> account(HttpServletRequest request, Principal principal) {
		return page(HttpStatus.OK, "Your account", accountBody(request, principal.getName()));
	}

	@PostMapping("/account/delete")
	Object delete(HttpServletRequest request, Principal principal, @RequestParam String password)
			throws jakarta.servlet.ServletException {
		if (!throttle.tryAttempt(request.getRemoteAddr())) {
			return tooMany();
		}
		if (!accounts.delete(principal.getName(), password)) {
			return page(HttpStatus.BAD_REQUEST, "Your account",
					"<p>The account was not deleted. Check the password.</p>" + accountBody(request, principal.getName()));
		}
		request.logout();
		return "redirect:/login?logout";
	}

	@PostMapping("/account/suspend")
	Object suspend(Principal principal, @RequestParam String login) {
		return suspension(principal, login, true);
	}

	@PostMapping("/account/restore")
	Object restore(Principal principal, @RequestParam String login) {
		return suspension(principal, login, false);
	}

	private Object suspension(Principal principal, String login, boolean suspended) {
		if (!accounts.isOwner(principal.getName())) {
			return page(HttpStatus.FORBIDDEN, "Not allowed", "<p><a href=\"/\">Back to Flowstate</a></p>");
		}
		accounts.suspend(login, suspended);
		return "redirect:/account";
	}

	private String otherAccounts(HttpServletRequest request) {
		var body = new StringBuilder("<h2>Other accounts</h2>");
		var others = accounts.others();
		if (others.isEmpty()) {
			body.append("<p>None yet.</p>");
		}
		for (var other : others) {
			var login = HtmlUtils.htmlEscape(other.login());
			body.append("<p>").append(login).append(other.suspended() ? " (suspended)" : "").append("</p>")
					.append(form(request, other.suspended() ? "/account/restore" : "/account/suspend",
							other.suspended() ? "Restore" : "Suspend",
							"<input type=\"hidden\" name=\"login\" value=\"" + login + "\">"));
		}
		return body.toString();
	}

	private String accountBody(HttpServletRequest request, String login) {
		var body = "<p>Signed in as " + HtmlUtils.htmlEscape(login) + "</p>";
		if (accounts.isOwner(login)) {
			body += "<p>This is the owner's account. Its password is set on the server.</p>" + otherAccounts(request);
		}
		else {
			body += "<h2>Delete this account</h2>" + form(request, "/account/delete", "Delete my account",
					field("password", "Password", "password", "current-password"));
		}
		return body + "<p><a href=\"/\">Back to Flowstate</a></p>";
	}

	private ResponseEntity<String> send(HttpServletRequest request, String email, boolean signingUp) {
		if (!throttle.tryAttempt(request.getRemoteAddr())) {
			return tooMany();
		}
		accounts.sendLink(email, signingUp);
		return page(HttpStatus.OK, "Check your email", CHECK_EMAIL);
	}

	private static ResponseEntity<String> askFor(HttpServletRequest request, String action, String title) {
		return page(HttpStatus.OK, title, form(request, action, "Send me a link",
				field("email", "Email", "email", "email")) + "<p><a href=\"/login\">Back to sign in</a></p>");
	}

	private static String signupForm(HttpServletRequest request) {
		return form(request, "/signup", "Send me a link", field("email", "Email", "email", "email")
				+ "<label><input type=\"checkbox\" name=\"agree\" value=\"yes\" required>I agree to the "
				+ "<a href=\"/terms\" target=\"_blank\">terms</a> and the "
				+ "<a href=\"/privacy\" target=\"_blank\">privacy policy</a></label>")
				+ "<p><a href=\"/login\">Back to sign in</a></p>";
	}

	private static String passwordForm(HttpServletRequest request, String token) {
		return form(request, "/password", "Save password",
				"<input type=\"hidden\" name=\"token\" value=\"" + HtmlUtils.htmlEscape(token) + "\">"
						+ field("password", "New password (12 characters or more)", "password", "new-password"));
	}

	private static String field(String name, String label, String type, String autocomplete) {
		return "<label>" + label + "<input name=\"" + name + "\" type=\"" + type + "\" autocomplete=\""
				+ autocomplete + "\" required></label>";
	}

	private static String form(HttpServletRequest request, String action, String button, String fields) {
		var csrf = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
		return "<form method=\"post\" action=\"" + action + "\">" + fields + "<input name=\"" + csrf.getParameterName()
				+ "\" type=\"hidden\" value=\"" + csrf.getToken() + "\"><button>" + button + "</button></form>";
	}

	private static ResponseEntity<String> missing() {
		return page(HttpStatus.NOT_FOUND, "Not found", "<p><a href=\"/login\">Sign in</a></p>");
	}

	private static ResponseEntity<String> tooMany() {
		return page(HttpStatus.TOO_MANY_REQUESTS, "Too many attempts", "<p>Wait a while and try again.</p>");
	}

	static ResponseEntity<String> page(HttpStatus status, String title, String body) {
		return ResponseEntity.status(status).contentType(MediaType.parseMediaType("text/html;charset=UTF-8"))
				// the address of the password page holds its token
				.header("Referrer-Policy", "no-referrer")
				.body("""
						<!doctype html><html lang="en"><head><meta charset="utf-8">
						<meta name="viewport" content="width=device-width, initial-scale=1"><title>%s · Flowstate</title>
						<style>body{font:16px system-ui,sans-serif;max-width:22rem;margin:4rem auto;padding:0 1rem}
						label{display:block;margin-bottom:1rem}input{display:block;width:100%%;box-sizing:border-box;padding:.5rem;margin-top:.25rem}
						input[type=checkbox]{display:inline;width:auto;margin:0 .5rem 0 0}
						button{padding:.5rem 1rem}</style></head><body><h1>%s</h1>%s</body></html>"""
						.formatted(title, title, body));
	}
}
