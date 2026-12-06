package com.rockfort.fulfillment.common;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeIn;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.annotations.servers.Server;
import org.springframework.context.annotation.Configuration;

/** Swagger UI: use the "Authorize" button with a JWT (from /auth/login) or an API key. */
@Configuration
@OpenAPIDefinition(
        info = @Info(title = "Multi-Warehouse Fulfillment Platform API", version = "v1",
                description = "Order ingestion, warehouse allocation and asynchronous fulfillment. "
                        + "Log in via POST /api/v1/auth/login, then click Authorize and paste the token."),
        // relative URL: "Try it out" calls whatever host/port the Swagger page was loaded from
        servers = @Server(url = "/", description = "Current host"),
        security = {@SecurityRequirement(name = "bearerAuth"), @SecurityRequirement(name = "apiKey")})
@SecurityScheme(name = "bearerAuth", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
@SecurityScheme(name = "apiKey", type = SecuritySchemeType.APIKEY, in = SecuritySchemeIn.HEADER, paramName = "X-API-Key")
public class OpenApiConfig {
}
