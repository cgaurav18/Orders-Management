package com.rockfort.fulfillment.order;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rockfort.fulfillment.catalog.Product;
import com.rockfort.fulfillment.catalog.ProductRepository;
import com.rockfort.fulfillment.common.ApiException;
import com.rockfort.fulfillment.common.Correlation;
import com.rockfort.fulfillment.common.DbErrors;
import com.rockfort.fulfillment.order.OrderDtos.CreateOrderRequest;
import com.rockfort.fulfillment.order.OrderDtos.OrderResponse;
import com.rockfort.fulfillment.order.OrderDtos.StatusHistoryResponse;
import com.rockfort.fulfillment.outbox.EventTypes;
import com.rockfort.fulfillment.outbox.OutboxService;
import com.rockfort.fulfillment.security.ApiKeyService;
import com.rockfort.fulfillment.security.AuthPrincipal;
import com.rockfort.fulfillment.security.CurrentUser;
import com.rockfort.fulfillment.security.Role;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * ORDER INGESTION with idempotency.
 * <pre>
 * 1. same Idempotency-Key seen before?   same body -> return existing order (safe retry)
 *                                         other body -> 422 (key misuse)
 * 2. same channel order number before?   -> 409 duplicate order
 * 3. validate SKUs, price from catalogue
 * 4. ONE transaction: order + items + status history + OrderCreated outbox event
 * 5. lost a race with an identical concurrent request? the DB unique constraint stops us,
 *    we roll back and answer with the order the winner created.
 * </pre>
 * Why the database and not Redis for idempotency? The check and the insert are then
 * atomic with the order itself, and it survives a Redis restart.
 */
@Slf4j
@Service
public class OrderIngestionService {

    private static final Pattern KEY_FORMAT = Pattern.compile("^[A-Za-z0-9._:-]{8,100}$");

    public record IngestResult(OrderResponse order, boolean replayed) {
    }

    private final OrderRepository orders;
    private final ProductRepository products;
    private final OrderLifecycle lifecycle;
    private final OutboxService outbox;
    private final TransactionTemplate tx;
    private final ObjectMapper objectMapper;
    private final OrderStatusHistoryRepository history;

    public OrderIngestionService(OrderRepository orders, ProductRepository products, OrderLifecycle lifecycle,
                                 OutboxService outbox, TransactionTemplate tx, ObjectMapper objectMapper,
                                 OrderStatusHistoryRepository history) {
        this.orders = orders;
        this.products = products;
        this.lifecycle = lifecycle;
        this.outbox = outbox;
        this.tx = tx;
        this.objectMapper = objectMapper;
        this.history = history;
    }

    public IngestResult ingest(CreateOrderRequest req, String idempotencyKey) {
        if (idempotencyKey == null || !KEY_FORMAT.matcher(idempotencyKey).matches()) {
            throw ApiException.badRequest("Idempotency-Key header must be 8-100 chars of [A-Za-z0-9._:-]");
        }
        AuthPrincipal caller = CurrentUser.get();
        UUID orgId = CurrentUser.resolveOrg(req.organizationId());
        String channel = resolveChannel(caller, req.channel());
        String requestHash = hash(req, channel);

        // 1. fast path: a retry of a request we already processed
        Optional<IngestResult> replay = findReplay(orgId, idempotencyKey, requestHash);
        if (replay.isPresent()) {
            return replay.get();
        }
        try {
            // 2-4. all-or-nothing
            OrderResponse created = tx.execute(status -> create(req, orgId, channel, idempotencyKey, requestHash, caller));
            return new IngestResult(created, false);
        } catch (DataIntegrityViolationException ex) {
            // 5. a concurrent request with the same key (or same order ref) committed first.
            //    Only a UNIQUE violation means "duplicate" – anything else is a real bug, rethrow it.
            if (!DbErrors.isUniqueViolation(ex)) {
                throw ex;
            }
            log.info("Duplicate order detected by DB unique constraint (key={})", idempotencyKey);
            return findReplay(orgId, idempotencyKey, requestHash)
                    .orElseThrow(() -> ApiException.conflict("Duplicate order: externalOrderRef already submitted"));
        }
    }

    private OrderResponse create(CreateOrderRequest req, UUID orgId, String channel, String key,
                                 String requestHash, AuthPrincipal caller) {
        String externalRef = req.externalOrderRef().trim();
        if (orders.existsByOrganizationIdAndChannelAndExternalOrderRef(orgId, channel, externalRef)) {
            throw ApiException.conflict("Duplicate order: " + channel + " order " + externalRef + " already exists");
        }

        // resolve all SKUs with ONE query; reject unknown / inactive ones
        Set<String> skus = req.items().stream().map(i -> normalizeSku(i.sku())).collect(Collectors.toCollection(TreeSet::new));
        if (skus.size() != req.items().size()) {
            throw ApiException.badRequest("Each SKU may appear only once per order");
        }
        Map<String, Product> bySku = products.findByOrganizationIdAndSkuIn(orgId, skus).stream()
                .filter(Product::isActive)
                .collect(Collectors.toMap(Product::getSku, Function.identity()));
        Set<String> unknown = new TreeSet<>(skus);
        unknown.removeAll(bySku.keySet());
        if (!unknown.isEmpty()) {
            throw ApiException.unprocessable("Unknown or inactive SKUs: " + unknown);
        }

        Order order = new Order();
        order.setOrganizationId(orgId);
        order.setApiClientId(caller.role() == Role.API_CLIENT ? caller.id() : null);
        order.setChannel(channel);
        order.setExternalOrderRef(externalRef);
        order.setIdempotencyKey(key);
        order.setRequestHash(requestHash);
        order.setCustomerName(req.customer().name().trim());
        order.setCustomerEmail(req.customer().email().trim().toLowerCase(Locale.ROOT));
        order.setShippingAddress(req.shippingAddress().trim());
        order.setShippingRegion(req.shippingRegion().toUpperCase(Locale.ROOT));
        order.setCurrency(req.currency() == null ? "INR" : req.currency());
        order.setCorrelationId(Correlation.current());

        BigDecimal total = BigDecimal.ZERO;
        for (CreateOrderRequest.Item line : req.items()) {
            Product p = bySku.get(normalizeSku(line.sku()));
            OrderItem item = new OrderItem();
            item.setProductId(p.getId());
            item.setSku(p.getSku());
            item.setQuantity(line.quantity());
            item.setUnitPrice(p.getUnitPrice());
            order.addItem(item);
            total = total.add(p.getUnitPrice().multiply(BigDecimal.valueOf(line.quantity())));
        }
        order.setTotalAmount(total);

        orders.saveAndFlush(order); // flush now -> unique-constraint violations surface here, inside the tx
        lifecycle.recordCreated(order, caller.name());
        outbox.append("Order", order.getId(), EventTypes.ORDER_CREATED, 1,
                orgId, order.getCorrelationId(), OrderEvents.OrderCreatedV1.from(order));

        log.info("Order {} created (channel={}, ref={}, items={}, total={})",
                order.getId(), channel, externalRef, order.getItems().size(), total);
        return toResponse(order);
    }

    private Optional<IngestResult> findReplay(UUID orgId, String key, String requestHash) {
        return Optional.ofNullable(tx.execute(status ->
                orders.findByOrganizationIdAndIdempotencyKey(orgId, key)
                        .map(existing -> {
                            if (!existing.getRequestHash().equals(requestHash)) {
                                throw ApiException.unprocessable(
                                        "Idempotency-Key was already used with a different request body");
                            }
                            return new IngestResult(toResponse(existing), true);
                        })
                        .orElse(null)));
    }

    private OrderResponse toResponse(Order order) {
        var hist = history.findByOrderIdOrderByCreatedAt(order.getId()).stream()
                .map(StatusHistoryResponse::from).toList();
        return OrderResponse.from(order, List.of(), null, List.of(), hist);
    }

    /** API clients always use the channel bound to their key; humans must name one. */
    private static String resolveChannel(AuthPrincipal caller, String requested) {
        if (caller.role() == Role.API_CLIENT) {
            return caller.channel();
        }
        if (requested == null) {
            throw ApiException.badRequest("channel is required when an order is entered by a user");
        }
        return requested;
    }

    private static String normalizeSku(String sku) {
        return sku.trim().toUpperCase(Locale.ROOT);
    }

    /** Fingerprint of the request: same key + different fingerprint = key misuse. */
    private String hash(CreateOrderRequest req, String channel) {
        try {
            return ApiKeyService.sha256(channel + "|" + objectMapper.writeValueAsString(req));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
