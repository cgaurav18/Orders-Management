package com.rockfort.fulfillment.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** Bound from {@code app.security.*}; secrets come from environment variables, never from the repo. */
@ConfigurationProperties("app.security")
public record SecurityProperties(String jwtSecret,
                                 Duration jwtTtl,
                                 String jwtIssuer,
                                 String superAdminEmail,
                                 String superAdminPassword) {
}
