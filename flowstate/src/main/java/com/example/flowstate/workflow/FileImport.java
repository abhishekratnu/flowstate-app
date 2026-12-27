package com.example.flowstate.workflow;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Takes new workflows from the file at startup, before the worker or the web server is running. A
 * mistake in the file stops the application.
 */
@Component
class FileImport implements SmartInitializingSingleton {

	private static final Logger LOG = LoggerFactory.getLogger(FileImport.class);

	private final WorkflowService workflows;
	private final String file;

	FileImport(WorkflowService workflows, @Value("${flowstate.workflows-file:}") String file) {
		this.workflows = workflows;
		this.file = file;
	}

	@Override
	public void afterSingletonsInstantiated() {
		if (!StringUtils.hasText(file)) {
			return;
		}
		String yaml;
		try {
			yaml = Files.readString(Path.of(file), StandardCharsets.UTF_8);
		}
		catch (IOException e) {
			throw new UncheckedIOException("cannot read workflow file " + file, e);
		}
		workflows.importNew(WorkflowFile.read(yaml))
				.forEach(name -> LOG.info("imported workflow '{}' from {}", name, file));
	}
}
