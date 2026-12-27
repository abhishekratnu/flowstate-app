package com.example.flowstate;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import com.github.kagkarlsson.scheduler.boot.config.DbSchedulerStarter;

/** Leaves jobs waiting in the table, for tests about what gets queued. */
@TestConfiguration(proxyBeanMethods = false)
public class NoWorker {

	@Bean
	DbSchedulerStarter neverStarts() {
		return () -> {
		};
	}
}
