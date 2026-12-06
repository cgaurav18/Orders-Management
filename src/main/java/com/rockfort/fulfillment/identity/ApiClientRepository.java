package com.rockfort.fulfillment.identity;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApiClientRepository extends JpaRepository<ApiClient, UUID> {

    Optional<ApiClient> findByKeyHashAndEnabledTrue(String keyHash);

    List<ApiClient> findByOrganizationIdOrderByName(UUID organizationId);
}
