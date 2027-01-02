package com.example.flowstate.api;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

import com.example.flowstate.connection.Connections;
import com.example.flowstate.installation.Installations;

/** Where an app sends the owner's browser back to. Needs the owner's login, like every page. */
@Controller
class OAuthCallbackController {

	private final Connections connections;
	private final Installations installations;

	OAuthCallbackController(Connections connections, Installations installations) {
		this.connections = connections;
		this.installations = installations;
	}

	/** Goes on to another page at once, so that the code does not stay in the address bar. */
	@GetMapping("/oauth/callback/{app}")
	String callback(@PathVariable String app, @RequestParam(required = false) String state,
			@RequestParam(required = false) String code, @RequestParam(required = false) String error,
			@RequestParam(name = "installation_id", required = false) String installation) {
		if (installations.handles(app)) {
			return "redirect:" + installations.finish(app, state, code, error, installation != null,
					InstallationController.callback(app));
		}
		try {
			return connections.finish(app, state, code, error) ? "redirect:/connections?connected"
					: "redirect:/connections?connected&noevents";
		}
		catch (Connections.NotConnected e) {
			// one of a few words of our own, never the app's text
			return "redirect:/connections?failed=" + e.getMessage();
		}
	}
}
