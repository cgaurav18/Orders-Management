package com.rockfort.fulfillment.catalog;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface ProductRepository extends JpaRepository<Product, UUID> {

    boolean existsByOrganizationIdAndSku(UUID organizationId, String sku);

    /** Used by order ingestion to resolve all SKUs of an order in one query. */
    List<Product> findByOrganizationIdAndSkuIn(UUID organizationId, Collection<String> skus);

    @Query("""
            select p from Product p
            where p.organizationId = :orgId
              and (:search is null
                   or lower(p.sku) like lower(concat('%', cast(:search as string), '%'))
                   or lower(p.name) like lower(concat('%', cast(:search as string), '%')))
            """)
    Page<Product> search(@Param("orgId") UUID orgId, @Param("search") String search, Pageable pageable);
}
