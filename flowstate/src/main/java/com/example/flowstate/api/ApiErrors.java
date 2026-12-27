package com.example.flowstate.api;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.example.flowstate.workflow.WorkflowService;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Every refusal has the same shape: a list of errors, each with the workflow and node it is about. */
@RestControllerAdvice(basePackageClasses = ApiErrors.class)
class ApiErrors {

	// bodies are read with this rather than by Spring, so that a misspelled field is refused
	static final JsonMapper STRICT = JsonMapper.builder()
			.enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.build();

	@ExceptionHandler
	ResponseEntity<Map<String, Object>> invalid(WorkflowService.Invalid e) {
		return error(HttpStatus.BAD_REQUEST, e.errors());
	}

	@ExceptionHandler
	ResponseEntity<Map<String, Object>> unreadable(IllegalArgumentException e) {
		return message(HttpStatus.BAD_REQUEST, e.getMessage());
	}

	@ExceptionHandler
	ResponseEntity<Map<String, Object>> unreadable(JacksonException e) {
		return message(HttpStatus.BAD_REQUEST, e.getOriginalMessage());
	}

	@ExceptionHandler
	ResponseEntity<Map<String, Object>> conflict(WorkflowService.Conflict e) {
		return message(HttpStatus.CONFLICT, e.getMessage());
	}

	@ExceptionHandler
	ResponseEntity<Map<String, Object>> notFound(WorkflowService.NotFound e) {
		return message(HttpStatus.NOT_FOUND, e.getMessage());
	}

	private static ResponseEntity<Map<String, Object>> message(HttpStatus status, String message) {
		return error(status, List.of(new WorkflowService.Error(null, null, message)));
	}

	private static ResponseEntity<Map<String, Object>> error(HttpStatus status, List<WorkflowService.Error> errors) {
		return ResponseEntity.status(status).body(Map.of("errors", errors));
	}
}
