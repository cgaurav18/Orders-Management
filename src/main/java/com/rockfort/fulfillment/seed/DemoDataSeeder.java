package com.rockfort.fulfillment.seed;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rockfort.fulfillment.integration.PaymentGateway;
import com.rockfort.fulfillment.order.OrderEvents;
import com.rockfort.fulfillment.security.ApiKeyService;
import com.rockfort.fulfillment.simulator.SimulatedPaymentGateway;
import com.rockfort.fulfillment.simulator.SimulatedShippingGateway;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * DEMO DATA SEEDER – run with {@code docker compose run --rm seeder}.
 * <p>
 * Creates 3 organizations, 10 warehouses, 100 products, users, API clients and 1,000 orders in
 * every lifecycle state. The data is CONSISTENT, as if the system had really processed it:
 * <ul>
 *   <li>each order has the status history, reservations, payment and shipments its state implies</li>
 *   <li>inventory numbers equal the sum of the movement ledger (initial stock + reserve/ship/release)</li>
 * </ul>
 * Some orders are left "in flight" so the system visibly works right after seeding:
 * <ul>
 *   <li>PENDING orders get an unpublished OrderCreated outbox event -> workers process them live</li>
 *   <li>pending payments / parcels in transit get matching simulator state -> the step-8 pollers settle them</li>
 *   <li>some reservations are already expired -> the step-8 expiry job cancels them</li>
 * </ul>
 * Deterministic (fixed random seed) and idempotent (does nothing if demo data already exists).
 * All names, e-mails and companies are fake.
 */
@Slf4j
@Component
@Profile("seed")
public class DemoDataSeeder implements ApplicationRunner {

    public static final String DEMO_PASSWORD = "Password@123";
    static final int ORDER_COUNT = 1000;

    // ------------------------------------------------------------------ in-memory model
    record Org(UUID id, String name, String slug, String domain, boolean allowSplit, int maxSplit, int orderShare) {
    }

    record Wh(UUID id, Org org, String code, String name, String city, int priority, List<String> regions, String status) {
    }

    record Product(UUID id, Org org, String sku, String name, BigDecimal price) {
    }

    record Client(UUID id, Org org, String name, String channel, String apiKey) {
    }

    static final class Inv {
        final UUID id = UUID.randomUUID();
        final Wh wh;
        final Product product;
        final int base;          // stock that is still free at the end
        int shipped;             // left the warehouse
        int reserved;            // still held for open orders
        Inv(Wh wh, Product product, int base) {
            this.wh = wh;
            this.product = product;
            this.base = base;
        }
    }

    /** Collects rows per table and writes them with JDBC batch inserts, in foreign-key order. */
    static final class Rows {
        final Map<String, List<Object[]>> bySql = new LinkedHashMap<>();
        void add(String sql, Object... values) {
            bySql.computeIfAbsent(sql, k -> new ArrayList<>()).add(values);
        }
        int count(String sql) {
            return bySql.getOrDefault(sql, List.of()).size();
        }
    }

    // ------------------------------------------------------------------ SQL
    static final String SQL_ORG = "INSERT INTO organizations (id, name, allow_split_shipments, max_split_warehouses, reservation_ttl_minutes, created_at) VALUES (?,?,?,?,30,?)";
    static final String SQL_WH = "INSERT INTO warehouses (id, organization_id, code, name, city, country, status, priority, delivery_regions, created_at, updated_at) VALUES (?,?,?,?,?,'IN',?,?,?::text[],?,?)";
    static final String SQL_USER = "INSERT INTO users (id, organization_id, email, password_hash, role, warehouse_id, created_at) VALUES (?,?,?,?,?,?,?)";
    static final String SQL_CLIENT = "INSERT INTO api_clients (id, organization_id, name, channel, key_prefix, key_hash, created_at) VALUES (?,?,?,?,?,?,?)";
    static final String SQL_PRODUCT = "INSERT INTO products (id, organization_id, sku, name, unit_price, created_at) VALUES (?,?,?,?,?,?)";
    static final String SQL_INV = "INSERT INTO inventory (id, organization_id, warehouse_id, product_id, available, reserved, updated_at) VALUES (?,?,?,?,?,?,?)";
    static final String SQL_ORDER = "INSERT INTO orders (id, organization_id, api_client_id, channel, external_order_ref, idempotency_key, request_hash, status, customer_name, customer_email, shipping_address, shipping_region, total_amount, currency, correlation_id, failure_reason, created_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,'INR',?,?,?,?)";
    static final String SQL_ITEM = "INSERT INTO order_items (id, order_id, product_id, sku, quantity, unit_price) VALUES (?,?,?,?,?,?)";
    static final String SQL_HISTORY = "INSERT INTO order_status_history (id, order_id, from_status, to_status, reason, actor, created_at) VALUES (?,?,?,?,?,?,?)";
    static final String SQL_RESERVATION = "INSERT INTO reservations (id, order_id, warehouse_id, product_id, quantity, status, expires_at, created_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?)";
    static final String SQL_PAYMENT = "INSERT INTO payments (id, order_id, provider, provider_payment_id, status, amount, attempts, last_error, last_event_at, created_at, updated_at) VALUES (?,?,'SIMPAY',?,?,?,1,?,?,?,?)";
    static final String SQL_SHIPMENT = "INSERT INTO shipments (id, order_id, warehouse_id, provider, provider_shipment_id, tracking_number, status, attempts, last_error, last_event_at, created_at, updated_at) VALUES (?,?,?,'SIMSHIP',?,?,?,1,?,?,?,?)";
    static final String SQL_MOVEMENT = "INSERT INTO inventory_movements (id, organization_id, inventory_id, type, available_delta, reserved_delta, order_id, reason, actor, created_at) VALUES (?,?,?,?,?,?,?,?,?,?)";
    static final String SQL_OUTBOX = "INSERT INTO outbox_events (id, organization_id, aggregate_type, aggregate_id, event_type, event_version, payload, correlation_id, created_at) VALUES (?,?,'Order',?,'OrderCreated',1,?::jsonb,?,?)";

    // ------------------------------------------------------------------ fake vocab
    static final String[] FIRST = {"Aarav", "Diya", "Kabir", "Meera", "Rohan", "Ananya", "Vikram", "Isha", "Arjun", "Sara",
            "Nikhil", "Pooja", "Rahul", "Neha", "Karan", "Tara", "Aditya", "Riya", "Siddharth", "Kavya"};
    static final String[] LAST = {"Sharma", "Iyer", "Patil", "Reddy", "Nair", "Gupta", "Kulkarni", "Das", "Mehta", "Joshi",
            "Rao", "Kapoor", "Menon", "Bose", "Chopra", "Shetty", "Pillai", "Verma", "Desai", "Naidu"};
    static final String[] STREETS = {"MG Road", "Station Road", "Park Street", "Lake View", "Hill Road", "Main Bazaar",
            "Ring Road", "Temple Street", "Garden Lane", "Market Road"};

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final PasswordEncoder passwordEncoder;
    private final ObjectMapper objectMapper;
    private final StringRedisTemplate redis;
    private final ConfigurableApplicationContext context;

    private final Random rnd = new Random(42);
    private final Instant now = Instant.now();
    private final Rows rows = new Rows();
    private final List<Consumer<StringRedisTemplate>> simulatorState = new ArrayList<>();

    private final List<Org> orgs = new ArrayList<>();
    private final List<Wh> warehouses = new ArrayList<>();
    private final List<Product> products = new ArrayList<>();
    private final List<Client> clients = new ArrayList<>();
    private final Map<String, Inv> inventory = new HashMap<>();
    private final Map<String, Integer> statusCount = new LinkedHashMap<>();

    public DemoDataSeeder(JdbcTemplate jdbc, TransactionTemplate tx, PasswordEncoder passwordEncoder,
                          ObjectMapper objectMapper, StringRedisTemplate redis, ConfigurableApplicationContext context) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.passwordEncoder = passwordEncoder;
        this.objectMapper = objectMapper;
        this.redis = redis;
        this.context = context;
    }

    @Override
    public void run(ApplicationArguments args) {
        Integer existing = jdbc.queryForObject("SELECT count(*) FROM organizations WHERE name = 'Acme Retail'", Integer.class);
        if (existing != null && existing > 0) {
            log.info("Demo data already present – nothing to do. (Fresh start: docker compose down -v)");
        } else {
            long started = System.currentTimeMillis();
            tx.executeWithoutResult(status -> seed());
            simulatorState.forEach(s -> s.accept(redis)); // provider-side state, after the DB commit
            log.info("Seeding finished in {} ms", System.currentTimeMillis() - started);
            printSummary();
        }
        int code = SpringApplication.exit(context, () -> 0);
        System.exit(code);
    }

    // ================================================================== the plan
    private void seed() {
        createOrganizations();
        createWarehouses();
        createUsersAndClients();
        createProducts();
        createInventoryRows();
        createOrders();
        finalizeInventory();   // needs the orders: initial stock = free stock + everything consumed
        flush();
    }

    // ------------------------------------------------------------------ tenants, warehouses, people
    private void createOrganizations() {
        orgs.add(new Org(UUID.randomUUID(), "Acme Retail", "acme", "acme.test", true, 3, 45));
        orgs.add(new Org(UUID.randomUUID(), "Globex Electronics", "globex", "globex.test", true, 2, 35));
        orgs.add(new Org(UUID.randomUUID(), "Initech Home", "initech", "initech.test", false, 1, 20));
        for (Org o : orgs) {
            rows.add(SQL_ORG, o.id(), o.name(), o.allowSplit(), o.maxSplit(), ts(daysAgo(60)));
        }
    }

    private void createWarehouses() {
        Org acme = orgs.get(0), globex = orgs.get(1), initech = orgs.get(2);
        addWh(acme, "PUNE-1", "Pune Fulfillment Center", "Pune", 10, List.of("MH", "GJ", "GA"), "ACTIVE");
        addWh(acme, "MUM-1", "Mumbai Hub", "Mumbai", 20, List.of("MH", "GJ"), "ACTIVE");
        addWh(acme, "BLR-1", "Bengaluru Fulfillment Center", "Bengaluru", 10, List.of("KA", "TN", "KL"), "ACTIVE");
        addWh(acme, "DEL-1", "Delhi NCR Hub", "Gurugram", 10, List.of("DL", "HR", "UP"), "ACTIVE");
        addWh(globex, "HYD-1", "Hyderabad DC", "Hyderabad", 10, List.of("TS", "AP", "KA"), "ACTIVE");
        addWh(globex, "CHN-1", "Chennai DC", "Chennai", 20, List.of("TN", "KA", "KL"), "ACTIVE");
        addWh(globex, "KOL-1", "Kolkata DC", "Kolkata", 10, List.of("WB", "OD"), "MAINTENANCE");
        addWh(initech, "AHM-1", "Ahmedabad Warehouse", "Ahmedabad", 10, List.of("GJ", "MH", "RJ"), "ACTIVE");
        addWh(initech, "JPR-1", "Jaipur Warehouse", "Jaipur", 20, List.of("RJ", "DL"), "ACTIVE");
        addWh(initech, "LKO-1", "Lucknow Warehouse", "Lucknow", 10, List.of("UP", "BR"), "ACTIVE");
    }

    private void addWh(Org org, String code, String name, String city, int priority, List<String> regions, String status) {
        Wh w = new Wh(UUID.randomUUID(), org, code, name, city, priority, regions, status);
        warehouses.add(w);
        rows.add(SQL_WH, w.id(), org.id(), code, name, city, status, priority,
                "{" + String.join(",", regions) + "}", ts(daysAgo(59)), ts(daysAgo(59)));
    }

    private void createUsersAndClients() {
        String hash = passwordEncoder.encode(DEMO_PASSWORD); // BCrypt is slow on purpose – hash once, reuse
        for (Org o : orgs) {
            rows.add(SQL_USER, UUID.randomUUID(), o.id(), "admin@" + o.domain(), hash, "ORG_ADMIN", null, ts(daysAgo(58)));
            Wh first = warehouses.stream().filter(w -> w.org() == o).findFirst().orElseThrow();
            String city = first.code().substring(0, first.code().indexOf('-')).toLowerCase();
            rows.add(SQL_USER, UUID.randomUUID(), o.id(), "manager." + city + "@" + o.domain(), hash,
                    "WAREHOUSE_MANAGER", first.id(), ts(daysAgo(58)));
            addClient(o, o.name() + " Web Store", "WEB_STORE", "fk_demo_" + o.slug() + "_webstore");
            addClient(o, o.name() + " Marketplace", "MARKETPLACE", "fk_demo_" + o.slug() + "_marketplace");
        }
    }

    private void addClient(Org org, String name, String channel, String apiKey) {
        Client c = new Client(UUID.randomUUID(), org, name, channel, apiKey);
        clients.add(c);
        rows.add(SQL_CLIENT, c.id(), org.id(), name, channel, apiKey.substring(0, 10), ApiKeyService.sha256(apiKey),
                ts(daysAgo(58)));
    }

    // ------------------------------------------------------------------ catalogue & stock
    private void createProducts() {
        addProducts(orgs.get(0), "ACM",
                new String[]{"T-Shirt", "Hoodie", "Jeans", "Sneakers", "Cap", "Backpack", "Socks", "Jacket", "Scarf", "Belt"},
                new String[]{"Black", "White", "Navy", "Grey"}, 299, 3499);
        addProducts(orgs.get(1), "GLX",
                new String[]{"USB-C Cable", "Power Bank", "Earbuds", "Smart Watch", "Keyboard", "Mouse", "Webcam"},
                new String[]{"Standard", "Pro", "Mini", "Max", "Lite"}, 199, 8999);
        addProducts(orgs.get(2), "INT",
                new String[]{"Desk Lamp", "Coffee Mug", "Cushion", "Wall Clock", "Plant Pot"},
                new String[]{"Small", "Medium", "Large", "XL", "Set of 2"}, 149, 2499);
    }

    private void addProducts(Org org, String prefix, String[] nouns, String[] variants, int minPrice, int maxPrice) {
        for (String noun : nouns) {
            for (String variant : variants) {
                String sku = prefix + "-" + code(noun) + "-" + code(variant);
                BigDecimal price = BigDecimal.valueOf(minPrice + rnd.nextInt(maxPrice - minPrice)).setScale(2);
                Product p = new Product(UUID.randomUUID(), org, sku, noun + " – " + variant, price);
                products.add(p);
                rows.add(SQL_PRODUCT, p.id(), org.id(), sku, p.name(), price, ts(daysAgo(57)));
            }
        }
    }

    private void createInventoryRows() {
        for (Wh w : warehouses) {
            for (Product p : products) {
                if (p.org() != w.org()) continue;
                int base = rnd.nextInt(100) < 8 ? 0 : 20 + rnd.nextInt(280); // ~8% out of stock
                inventory.put(key(w, p), new Inv(w, p, base));
            }
        }
    }

    /** Writes the inventory rows and the initial "goods received" movement, now that consumption is known. */
    private void finalizeInventory() {
        for (Inv inv : inventory.values()) {
            int initial = inv.base + inv.shipped + inv.reserved;
            if (initial > 0) {
                movement(inv, "ADJUSTMENT", initial, 0, null, "initial stock (GRN, seed)", "seeder", daysAgo(45));
            }
            // available = what is left after everything reserved/shipped; reserved = open orders
            rows.add(SQL_INV, inv.id, inv.wh.org().id(), inv.wh.id(), inv.product.id(), inv.base, inv.reserved, ts(now));
        }
    }

    // ------------------------------------------------------------------ orders
    private void createOrders() {
        int seq = 100_000;
        for (Org org : orgs) {
            int count = ORDER_COUNT * org.orderShare() / 100;
            List<Wh> active = warehouses.stream().filter(w -> w.org() == org && w.status().equals("ACTIVE")).toList();
            List<String> regions = active.stream().flatMap(w -> w.regions().stream()).distinct().toList();
            List<Product> catalogue = products.stream().filter(p -> p.org() == org).toList();
            List<Client> orgClients = clients.stream().filter(c -> c.org() == org).toList();
            for (int i = 0; i < count; i++) {
                createOrder(org, ++seq, active, regions, catalogue, orgClients.get(rnd.nextInt(orgClients.size())));
            }
        }
    }

    /** Scenario = the path of statuses this order went through. */
    private List<String> pickPath() {
        int r = rnd.nextInt(100);
        if (r < 55) return List.of("PENDING", "INVENTORY_RESERVED", "PAYMENT_CONFIRMED", "PROCESSING", "SHIPPED", "DELIVERED");
        if (r < 63) return List.of("PENDING", "INVENTORY_RESERVED", "PAYMENT_CONFIRMED", "PROCESSING", "SHIPPED");
        if (r < 65) return List.of("PENDING", "INVENTORY_RESERVED", "PAYMENT_CONFIRMED", "PROCESSING");
        if (r < 67) return List.of("PENDING", "INVENTORY_RESERVED", "PAYMENT_CONFIRMED");
        if (r < 73) return List.of("PENDING", "INVENTORY_RESERVED");
        if (r < 75) return List.of("PENDING");
        if (r < 79) return List.of("PENDING", "CANCELLED");
        if (r < 84) return List.of("PENDING", "INVENTORY_RESERVED", "CANCELLED");
        if (r < 87) return List.of("PENDING", "INVENTORY_RESERVED", "PAYMENT_CONFIRMED", "CANCELLED");
        if (r < 92) return List.of("PENDING", "FAILED");                                   // no stock
        if (r < 97) return List.of("PENDING", "INVENTORY_RESERVED", "FAILED");             // payment declined
        return List.of("PENDING", "INVENTORY_RESERVED", "PAYMENT_CONFIRMED", "PROCESSING", "FAILED"); // courier refused
    }

    private void createOrder(Org org, int seq, List<Wh> active, List<String> regions, List<Product> catalogue,
                             Client client) {
        List<String> path = pickPath();
        String finalStatus = path.getLast();
        statusCount.merge(finalStatus, 1, Integer::sum);

        UUID orderId = UUID.randomUUID();
        UUID correlationId = UUID.randomUUID();
        String channelCode = client.channel().equals("WEB_STORE") ? "WEB" : "MKT";
        String ref = org.slug().toUpperCase().substring(0, 3) + "-" + channelCode + "-" + seq;
        Instant created = createdAtFor(finalStatus, path);

        // customer
        String first = FIRST[rnd.nextInt(FIRST.length)], last = LAST[rnd.nextInt(LAST.length)];
        String email = (first + "." + last + seq).toLowerCase() + "@example.test";
        String region = regions.get(rnd.nextInt(regions.size()));
        String address = (1 + rnd.nextInt(200)) + ", " + STREETS[rnd.nextInt(STREETS.length)] + ", " + region;

        // lines: 1-3 distinct products
        List<Product> shuffled = new ArrayList<>(catalogue);
        Collections.shuffle(shuffled, rnd);
        int lineCount = 1 + rnd.nextInt(3);
        Map<Product, Integer> lines = new LinkedHashMap<>();
        for (int i = 0; i < lineCount; i++) lines.put(shuffled.get(i), 1 + rnd.nextInt(3));
        BigDecimal total = lines.entrySet().stream()
                .map(e -> e.getKey().price().multiply(BigDecimal.valueOf(e.getValue())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        // allocation: best-priority warehouse serving the region; sometimes split the last line
        List<Wh> serving = active.stream().filter(w -> w.regions().contains(region))
                .sorted((a, b) -> Integer.compare(a.priority(), b.priority())).toList();
        Map<Product, Wh> allocation = new LinkedHashMap<>();
        boolean split = org.allowSplit() && lineCount > 1 && serving.size() > 1 && rnd.nextInt(100) < 20;
        int idx = 0;
        for (Product p : lines.keySet()) {
            allocation.put(p, split && ++idx == lineCount ? serving.get(1) : serving.get(0));
        }

        // timestamps for every status on the path
        Map<String, Instant> at = new LinkedHashMap<>();
        Instant t = created;
        for (String s : path) {
            t = t.plus(stepDuration(s));
            at.put(s, s.equals("PENDING") ? created : t);
        }

        String failureReason = switch (finalStatus) {
            case "FAILED" -> path.size() == 2 ? "Insufficient stock across all eligible warehouses"
                    : path.size() == 3 ? "payment declined: card declined: insufficient funds"
                    : "SimShip: address not serviceable in region " + region;
            case "CANCELLED" -> path.size() == 3 && rnd.nextBoolean()
                    ? "cancelled: reservation expired before payment" : "cancelled: customer request";
            default -> null;
        };

        rows.add(SQL_ORDER, orderId, org.id(), client.id(), client.channel(), ref, "seed-" + ref,
                ApiKeyService.sha256(ref), finalStatus, first + " " + last, email, address, region, total,
                correlationId, failureReason, ts(created), ts(at.get(finalStatus)));
        lines.forEach((p, qty) -> rows.add(SQL_ITEM, UUID.randomUUID(), orderId, p.id(), p.sku(), qty, p.price()));

        // status history
        String prev = null;
        for (String s : path) {
            rows.add(SQL_HISTORY, UUID.randomUUID(), orderId, prev, s, reasonFor(s, failureReason, serving, split),
                    actorFor(s, client), ts(at.get(s)));
            prev = s;
        }

        boolean reserved = path.contains("INVENTORY_RESERVED");
        boolean paid = path.contains("PAYMENT_CONFIRMED");
        boolean shipped = path.contains("SHIPPED");

        // reservations + stock movements
        if (reserved) {
            Instant reservedAt = at.get("INVENTORY_RESERVED");
            Instant expiresAt = reservedAt.plus(Duration.ofMinutes(30));
            String resStatus = shipped ? "SHIPPED"
                    : (finalStatus.equals("CANCELLED") || finalStatus.equals("FAILED")) ? "RELEASED" : "RESERVED";
            for (var e : lines.entrySet()) {
                Product p = e.getKey();
                int qty = e.getValue();
                Inv inv = inventory.get(key(allocation.get(p), p));
                rows.add(SQL_RESERVATION, UUID.randomUUID(), orderId, inv.wh.id(), p.id(), qty, resStatus,
                        ts(expiresAt), ts(reservedAt), ts(at.get(finalStatus)));
                movement(inv, "RESERVE", -qty, qty, orderId, "reserved for order", "reservation-worker", reservedAt);
                switch (resStatus) {
                    case "SHIPPED" -> {
                        inv.shipped += qty;
                        movement(inv, "SHIP", 0, -qty, orderId, "shipped", "shipment-worker", at.get("SHIPPED"));
                    }
                    case "RELEASED" -> movement(inv, "RELEASE", qty, -qty, orderId,
                            "compensation: " + (finalStatus.equals("FAILED") ? "OrderFailed" : "OrderCancelled"),
                            "compensation-worker", at.get(finalStatus));
                    default -> inv.reserved += qty;
                }
            }
        }

        // payment
        UUID paymentId = UUID.randomUUID();
        if (paid) {
            boolean refunded = finalStatus.equals("CANCELLED") || finalStatus.equals("FAILED");
            rows.add(SQL_PAYMENT, paymentId, orderId, "pay_seed" + seq, refunded ? "REFUNDED" : "CONFIRMED", total,
                    null, ts(at.get("PAYMENT_CONFIRMED")), ts(at.get("INVENTORY_RESERVED")), ts(at.get(finalStatus)));
        } else if (finalStatus.equals("FAILED") && reserved) {
            rows.add(SQL_PAYMENT, paymentId, orderId, "pay_seed" + seq, "FAILED", total,
                    "card declined: insufficient funds", ts(at.get("FAILED")), ts(at.get("INVENTORY_RESERVED")), ts(at.get("FAILED")));
        } else if (finalStatus.equals("INVENTORY_RESERVED") && rnd.nextBoolean()) {
            // payment is pending at the provider; it will settle a few minutes from now (poller, step 8)
            String pid = "pay_seed" + seq;
            rows.add(SQL_PAYMENT, paymentId, orderId, pid, "PENDING", total, null, null,
                    ts(at.get("INVENTORY_RESERVED")), ts(at.get("INVENTORY_RESERVED")));
            Instant settleAt = now.plus(Duration.ofMinutes(1 + rnd.nextInt(5)));
            BigDecimal amount = total;
            simulatorState.add(r -> {
                SimulatedPaymentGateway.storePaymentState(r, pid, paymentId, PaymentGateway.Outcome.SUCCEEDED, null, settleAt, amount);
                SimulatedPaymentGateway.storePaymentReference(r, paymentId, pid);
            });
        }

        // shipments: one per warehouse used
        if (shipped || (finalStatus.equals("FAILED") && path.contains("PROCESSING"))) {
            Set<Wh> used = new LinkedHashSet<>(allocation.values());
            for (Wh w : used) {
                UUID shipmentId = UUID.randomUUID();
                if (!shipped) { // courier refused
                    rows.add(SQL_SHIPMENT, shipmentId, orderId, w.id(), null, null, "FAILED", failureReason, null,
                            ts(at.get("FAILED")), ts(at.get("FAILED")));
                    continue;
                }
                String sid = "shp_seed" + seq + w.code().toLowerCase().replace("-", "");
                String tracking = "SIM" + (1_000_000_000L + Math.abs(rnd.nextLong() % 8_999_999_999L));
                boolean delivered = finalStatus.equals("DELIVERED");
                String status = delivered ? "DELIVERED" : (rnd.nextBoolean() ? "IN_TRANSIT" : "CREATED");
                rows.add(SQL_SHIPMENT, shipmentId, orderId, w.id(), sid, tracking, status, null,
                        delivered ? ts(at.get("DELIVERED")) : null, ts(at.get("SHIPPED")), ts(at.get(finalStatus)));
                if (!delivered) {
                    // the courier will report delivery a few minutes from now (poller, step 8)
                    Instant deliveredAt = now.plus(Duration.ofMinutes(2 + rnd.nextInt(8)));
                    simulatorState.add(r -> {
                        SimulatedShippingGateway.storeShipmentState(r, sid, shipmentId, tracking, at.get("SHIPPED"), deliveredAt);
                        SimulatedShippingGateway.storeShipmentReference(r, shipmentId, sid);
                    });
                }
            }
        }

        // brand-new orders: an unpublished OrderCreated event -> processed live by the workers
        if (finalStatus.equals("PENDING")) {
            var payload = new OrderEvents.OrderCreatedV1(orderId, org.id(), client.channel(), ref, region, total, "INR",
                    lines.entrySet().stream().map(e -> new OrderEvents.OrderCreatedV1.Line(e.getKey().id(),
                            e.getKey().sku(), e.getValue(), e.getKey().price())).toList());
            rows.add(SQL_OUTBOX, UUID.randomUUID(), org.id(), orderId, json(payload), correlationId, ts(created));
        }
    }

    /** Old for finished orders, recent for orders still in flight. */
    private Instant createdAtFor(String finalStatus, List<String> path) {
        return switch (finalStatus) {
            case "PENDING" -> now.minusSeconds(5 + rnd.nextInt(60));
            case "INVENTORY_RESERVED" -> rnd.nextInt(100) < 30
                    ? now.minus(Duration.ofMinutes(90 + rnd.nextInt(120)))   // reservation already expired
                    : now.minus(Duration.ofMinutes(1 + rnd.nextInt(15)));    // still within its 30 min
            case "PAYMENT_CONFIRMED", "PROCESSING" -> now.minus(Duration.ofMinutes(30 + rnd.nextInt(90)));
            case "SHIPPED" -> now.minus(Duration.ofHours(3 + rnd.nextInt(20)));
            default -> now.minus(Duration.ofHours(96 + rnd.nextInt(24 * 26)));  // 4-30 days ago
        };
    }

    private Duration stepDuration(String status) {
        return switch (status) {
            case "INVENTORY_RESERVED" -> Duration.ofSeconds(1 + rnd.nextInt(5));
            case "PAYMENT_CONFIRMED" -> Duration.ofSeconds(10 + rnd.nextInt(120));
            case "PROCESSING" -> Duration.ofSeconds(1 + rnd.nextInt(5));
            case "SHIPPED" -> Duration.ofMinutes(20 + rnd.nextInt(100));
            case "DELIVERED" -> Duration.ofHours(24 + rnd.nextInt(48));
            case "CANCELLED", "FAILED" -> Duration.ofMinutes(1 + rnd.nextInt(30));
            default -> Duration.ZERO;
        };
    }

    private static String reasonFor(String status, String failureReason, List<Wh> serving, boolean split) {
        return switch (status) {
            case "PENDING" -> "order received";
            case "INVENTORY_RESERVED" -> "reserved in " + (split ? 2 : 1) + " warehouse(s)";
            case "PAYMENT_CONFIRMED" -> "payment confirmed";
            case "PROCESSING" -> "picking and packing";
            case "SHIPPED" -> "parcel(s) handed to SIMSHIP";
            case "DELIVERED" -> "all parcels delivered";
            default -> failureReason;
        };
    }

    private static String actorFor(String status, Client client) {
        return switch (status) {
            case "PENDING" -> client.name();
            case "INVENTORY_RESERVED" -> "reservation-worker";
            case "PAYMENT_CONFIRMED" -> "payment-worker";
            case "PROCESSING" -> "processing-worker";
            case "SHIPPED" -> "shipment-worker";
            case "DELIVERED" -> "webhook:SIMSHIP";
            case "CANCELLED" -> "admin@" + client.org().domain();
            default -> "worker";
        };
    }

    // ------------------------------------------------------------------ helpers
    private void movement(Inv inv, String type, int availableDelta, int reservedDelta, UUID orderId, String reason,
                          String actor, Instant at) {
        rows.add(SQL_MOVEMENT, UUID.randomUUID(), inv.wh.org().id(), inv.id, type, availableDelta, reservedDelta,
                orderId, reason, actor, ts(at));
    }

    /** Batch insert in foreign-key order. */
    private void flush() {
        for (String sql : List.of(SQL_ORG, SQL_WH, SQL_USER, SQL_CLIENT, SQL_PRODUCT, SQL_INV, SQL_ORDER, SQL_ITEM,
                SQL_HISTORY, SQL_RESERVATION, SQL_PAYMENT, SQL_SHIPMENT, SQL_MOVEMENT, SQL_OUTBOX)) {
            List<Object[]> batch = rows.bySql.getOrDefault(sql, List.of());
            for (int from = 0; from < batch.size(); from += 500) {
                jdbc.batchUpdate(sql, batch.subList(from, Math.min(from + 500, batch.size())));
            }
        }
    }

    private void printSummary() {
        log.info("""

                ==================== DEMO DATA ====================
                organizations : {}   warehouses : {}   products : {}
                inventory rows: {}   movements  : {}
                orders        : {}   {}
                order items   : {}   payments   : {}   shipments : {}
                outbox (live) : {} PENDING orders will be processed by the workers now

                Logins (password for all: {}):
                  super admin    : from SUPERADMIN_EMAIL / SUPERADMIN_PASSWORD in .env
                  org admins     : admin@acme.test, admin@globex.test, admin@initech.test
                  wh managers    : manager.pune@acme.test, manager.hyd@globex.test, manager.ahm@initech.test
                API keys (X-API-Key, demo only):
                  fk_demo_acme_webstore, fk_demo_acme_marketplace,
                  fk_demo_globex_webstore, fk_demo_globex_marketplace,
                  fk_demo_initech_webstore, fk_demo_initech_marketplace
                ===================================================""",
                rows.count(SQL_ORG), rows.count(SQL_WH), rows.count(SQL_PRODUCT),
                rows.count(SQL_INV), rows.count(SQL_MOVEMENT),
                rows.count(SQL_ORDER), statusCount,
                rows.count(SQL_ITEM), rows.count(SQL_PAYMENT), rows.count(SQL_SHIPMENT),
                rows.count(SQL_OUTBOX), DEMO_PASSWORD);
    }

    private String json(Object o) {
        try {
            return objectMapper.writeValueAsString(o);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String key(Wh w, Product p) {
        return w.id() + "|" + p.id();
    }

    private static String code(String s) {
        String letters = s.toUpperCase().replaceAll("[^A-Z0-9]", "");
        return letters.substring(0, Math.min(5, letters.length()));
    }

    private Instant daysAgo(int days) {
        return now.minus(Duration.ofDays(days));
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }
}
