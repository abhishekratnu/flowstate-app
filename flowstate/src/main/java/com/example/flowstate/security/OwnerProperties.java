package com.example.flowstate.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** The one login, taken from the environment. */
@ConfigurationProperties("flowstate.owner")
public record OwnerProperties(String username, String passwordHash) {
}
