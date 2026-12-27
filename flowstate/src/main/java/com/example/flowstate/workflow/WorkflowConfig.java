package com.example.flowstate.workflow;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class WorkflowConfig {

	@Bean
	static Clock systemClock() {
		return Clock.systemUTC();
	}
}
