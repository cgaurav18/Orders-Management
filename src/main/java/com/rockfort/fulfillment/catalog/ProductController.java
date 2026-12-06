package com.rockfort.fulfillment.catalog;

import com.rockfort.fulfillment.common.ApiException;
import com.rockfort.fulfillment.common.PageResponse;
import com.rockfort.fulfillment.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

/** Simple catalogue CRUD – no business logic beyond validation and tenant scoping. */
@Tag(name = "Products")
@RestController
@RequestMapping("/api/v1/products")
public class ProductController {

    public record CreateProductRequest(
            @NotBlank @Pattern(regexp = "^[A-Za-z0-9][A-Za-z0-9_-]{1,63}$", message = "letters, digits, '-' and '_' (2-64)") String sku,
            @NotBlank @Size(max = 200) String name,
            @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal unitPrice,
            UUID organizationId) {
    }

    public record UpdateProductRequest(
            @NotBlank @Size(max = 200) String name,
            @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal unitPrice,
            @NotNull Boolean active) {
    }

    public record ProductResponse(UUID id, UUID organizationId, String sku, String name, BigDecimal unitPrice,
                                  boolean active, Instant createdAt) {
        static ProductResponse from(Product p) {
            return new ProductResponse(p.getId(), p.getOrganizationId(), p.getSku(), p.getName(), p.getUnitPrice(),
                    p.isActive(), p.getCreatedAt());
        }
    }

    private final ProductRepository products;

    public ProductController(ProductRepository products) {
        this.products = products;
    }

    @Operation(summary = "Create a product / SKU")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ORG_ADMIN')")
    @Transactional
    public ProductResponse create(@Valid @RequestBody CreateProductRequest req) {
        UUID orgId = CurrentUser.resolveOrg(req.organizationId());
        String sku = req.sku().toUpperCase(Locale.ROOT);
        if (products.existsByOrganizationIdAndSku(orgId, sku)) {
            throw ApiException.conflict("SKU already exists in this organization");
        }
        Product p = new Product();
        p.setOrganizationId(orgId);
        p.setSku(sku);
        p.setName(req.name().trim());
        p.setUnitPrice(req.unitPrice());
        return ProductResponse.from(products.save(p));
    }

    @Operation(summary = "Search products by SKU or name (paged)")
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true)
    public PageResponse<ProductResponse> list(@RequestParam(required = false) UUID organizationId,
                                              @RequestParam(required = false) String search,
                                              @RequestParam(defaultValue = "0") int page,
                                              @RequestParam(defaultValue = "20") int size) {
        UUID orgId = CurrentUser.resolveOrg(organizationId);
        var pageable = PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, 100), Sort.by("sku"));
        String term = (search == null || search.isBlank()) ? null : search.trim();
        return PageResponse.of(products.search(orgId, term, pageable), ProductResponse::from);
    }

    @GetMapping("/{id}")
    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true)
    public ProductResponse get(@PathVariable UUID id) {
        return ProductResponse.from(load(id));
    }

    @Operation(summary = "Update name, price or deactivate a product")
    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ORG_ADMIN')")
    @Transactional
    public ProductResponse update(@PathVariable UUID id, @Valid @RequestBody UpdateProductRequest req) {
        Product p = load(id);
        p.setName(req.name().trim());
        p.setUnitPrice(req.unitPrice());
        p.setActive(req.active());
        return ProductResponse.from(p);
    }

    private Product load(UUID id) {
        return products.findById(id)
                .filter(p -> CurrentUser.canAccessOrg(p.getOrganizationId()))
                .orElseThrow(() -> ApiException.notFound("Product"));
    }
}
