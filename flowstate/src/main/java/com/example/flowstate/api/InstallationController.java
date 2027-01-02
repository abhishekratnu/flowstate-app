package com.example.flowstate.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import com.example.flowstate.installation.Installations;

/** Apps a user installs on their account there. */
@RestController
@RequestMapping("/api/installations")
class InstallationController {

	record Account(long id, String account, boolean suspended, Instant createdAt) {
	}

	/** @param callback and {@code eventsUrl} are the addresses to register with the app */
	record App(String id, String label, List<String> missing, boolean connects, String callback, String eventsUrl,
			List<Account> installations) {
	}

	record Overview(List<App> apps) {
	}

	record Start(String app) {
	}

	private final Installations installations;
	private final String publicUrl;

	InstallationController(Installations installations, @Value("${flowstate.public-url}") String publicUrl) {
		this.installations = installations;
		this.publicUrl = publicUrl.replaceAll("/+$", "");
	}

	@GetMapping
	Overview all() {
		return new Overview(installations.apps().stream()
				.map(app -> new App(app.id(), app.label(), app.missing(), app.connects(), callback(app.id()),
						publicUrl + "/hooks/app/" + app.id(),
						app.installations().stream()
								.map(row -> new Account(row.id(), row.account(), row.suspended(), row.createdAt()))
								.toList()))
				.toList());
	}

	@PostMapping(consumes = "application/json")
	Map<String, String> start(@RequestBody String body) {
		var app = ApiErrors.STRICT.readValue(body, Start.class).app();
		return Map.of("url", installations.start(app, callback(app)));
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void disconnect(@PathVariable long id) {
		if (!installations.disconnect(id)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
	}

	/** As the user's browser reaches this server. */
	static String callback(String app) {
		return ServletUriComponentsBuilder.fromCurrentContextPath().path("/oauth/callback/{app}")
				.buildAndExpand(String.valueOf(app)).encode().toUriString();
	}
}
