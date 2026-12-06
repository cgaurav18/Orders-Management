package com.rockfort.fulfillment.identity;

import com.rockfort.fulfillment.common.ApiException;
import com.rockfort.fulfillment.identity.IdentityDtos.ApiClientCreatedResponse;
import com.rockfort.fulfillment.identity.IdentityDtos.ApiClientResponse;
import com.rockfort.fulfillment.identity.IdentityDtos.CreateApiClientRequest;
import com.rockfort.fulfillment.security.ApiKeyService;
import com.rockfort.fulfillment.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@Tag(name = "API clients (sales channels)")
@RestController
@RequestMapping("/api/v1/api-clients")
@PreAuthorize("hasAnyRole('SUPER_ADMIN','ORG_ADMIN')")
public class ApiClientController {

    private final ApiClientRepository clients;
    private final OrganizationRepository organizations;
    private final ApiKeyService apiKeyService;

    public ApiClientController(ApiClientRepository clients, OrganizationRepository organizations,
                               ApiKeyService apiKeyService) {
        this.clients = clients;
        this.organizations = organizations;
        this.apiKeyService = apiKeyService;
    }

    @Operation(summary = "Register a sales channel and get its API key (shown only once)")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public ApiClientCreatedResponse create(@Valid @RequestBody CreateApiClientRequest req) {
        UUID orgId = CurrentUser.resolveOrg(req.organizationId());
        if (!organizations.existsById(orgId)) {
            throw ApiException.notFound("Organization");
        }
        String rawKey = apiKeyService.generateKey();

        ApiClient client = new ApiClient();
        client.setOrganizationId(orgId);
        client.setName(req.name().trim());
        client.setChannel(req.channel());
        client.setKeyPrefix(rawKey.substring(0, 10));
        client.setKeyHash(ApiKeyService.sha256(rawKey));
        clients.save(client);
        return new ApiClientCreatedResponse(ApiClientResponse.from(client), rawKey);
    }

    @GetMapping
    public List<ApiClientResponse> list(@RequestParam(required = false) UUID organizationId) {
        UUID orgId = CurrentUser.resolveOrg(organizationId);
        return clients.findByOrganizationIdOrderByName(orgId).stream().map(ApiClientResponse::from).toList();
    }

    @Operation(summary = "Revoke an API key (the client is disabled, history is kept)")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void revoke(@PathVariable UUID id) {
        ApiClient client = clients.findById(id)
                .filter(c -> CurrentUser.canAccessOrg(c.getOrganizationId()))
                .orElseThrow(() -> ApiException.notFound("API client"));
        client.setEnabled(false);
    }
}
