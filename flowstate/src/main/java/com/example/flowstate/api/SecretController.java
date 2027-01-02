package com.example.flowstate.api;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.flowstate.secret.UserSecrets;

/** The signed-in user's secrets. A value goes in and never comes out. */
@RestController
@RequestMapping("/api/secrets")
class SecretController {

	record Value(String value) {
	}

	private final UserSecrets secrets;

	SecretController(UserSecrets secrets) {
		this.secrets = secrets;
	}

	@GetMapping
	List<String> names() {
		return secrets.names();
	}

	@PutMapping("/{name}")
	ResponseEntity<Void> save(@PathVariable String name, @RequestBody byte[] body) {
		secrets.save(name, ApiErrors.STRICT.readValue(body, Value.class).value());
		return ResponseEntity.noContent().build();
	}

	@DeleteMapping("/{name}")
	ResponseEntity<Void> delete(@PathVariable String name) {
		return (secrets.delete(name) ? ResponseEntity.noContent() : ResponseEntity.notFound()).build();
	}
}
