package com.example.flowstate.api;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

import com.example.flowstate.connection.Connections;

/** Where an app sends the owner's browser back to. Needs the owner's login, like every page. */
@Controller
class OAuthCallbackController {

	private final Connections connections;

	OAuthCallbackController(Connections connections) {
		this.connections = connections;
	}

	/** Goes on to a page of ours at once, so that the code does not stay in the address bar. */
	@GetMapping("/oauth/callback/{app}")
	String callback(@PathVariable String app, @RequestParam(required = false) String state,
			@RequestParam(required = false) String code, @RequestParam(required = false) String error) {
		try {
			connections.finish(app, state, code, error);
			return "redirect:/connections?connected";
		}
		catch (Connections.NotConnected e) {
			// one of a few words of our own, never the app's text
			return "redirect:/connections?failed=" + e.getMessage();
		}
	}
}
