package com.example.flowstate.api;

import java.security.Principal;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.flowstate.undo.UndoService;

/** Undoing a run: a preview, a confirmation, and settling what did not go through. */
@RestController
@RequestMapping("/api/runs/{id}/undo")
class UndoController {

	record Decision(String decision) {
	}

	private final UndoService undo;

	UndoController(UndoService undo) {
		this.undo = undo;
	}

	@GetMapping
	UndoService.View view(@PathVariable long id) {
		return undo.view(id);
	}

	@PostMapping
	UndoService.View start(@PathVariable long id, Principal owner) {
		undo.start(id, owner.getName());
		return undo.view(id);
	}

	@PostMapping(path = "/actions/{action}", consumes = "application/json")
	UndoService.View decide(@PathVariable long id, @PathVariable long action, @RequestBody String body,
			Principal owner) {
		var decision = ApiErrors.STRICT.readValue(body, Decision.class).decision();
		if (!"send-again".equals(decision) && !"done".equals(decision)) {
			throw new IllegalArgumentException("'decision' must be send-again or done");
		}
		undo.decide(id, action, decision.equals("send-again"), owner.getName());
		return undo.view(id);
	}
}
