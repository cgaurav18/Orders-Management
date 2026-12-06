package com.rockfort.fulfillment.allocation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * WAREHOUSE ALLOCATION ENGINE – a pure function (no database, no Spring), easy to unit test.
 * <p>
 * Input: order lines, the candidate warehouses (already filtered to ACTIVE ones that deliver to
 * the order's region, sorted by priority) with their available stock, and the org's rules.
 * <p>
 * Algorithm:
 * <ol>
 *   <li><b>Single warehouse first</b> – the highest-priority warehouse that can ship the WHOLE
 *       order wins (one parcel = cheapest, fastest for the customer).</li>
 *   <li><b>Split</b> (only if the org allows it) – greedy: repeatedly pick the warehouse that can
 *       cover the most remaining units (ties broken by priority), take what it has, repeat until
 *       everything is covered. This keeps the number of parcels low. Stops with a failure if more
 *       than {@code maxWarehouses} would be needed.</li>
 *   <li>Otherwise fail with a human-readable reason.</li>
 * </ol>
 * The stock numbers are a snapshot read WITHOUT locks. That is fine: the actual reservation uses
 * the atomic conditional UPDATE, and if stock changed in the meantime the job is retried and
 * re-planned with fresh numbers.
 */
public final class AllocationEngine {

    private AllocationEngine() {
    }

    public record Line(UUID productId, int quantity) {
    }

    /** @param available productId -> available units in this warehouse */
    public record Candidate(UUID warehouseId, String code, int priority, Map<UUID, Integer> available) {
        int stockOf(UUID productId) {
            return available.getOrDefault(productId, 0);
        }
    }

    public record Rules(boolean allowSplit, int maxWarehouses) {
    }

    public record Allocation(UUID warehouseId, UUID productId, int quantity) {
    }

    public record Plan(List<Allocation> allocations, String failureReason) {
        public boolean success() {
            return failureReason == null;
        }

        public long warehouseCount() {
            return allocations.stream().map(Allocation::warehouseId).distinct().count();
        }

        static Plan failed(String reason) {
            return new Plan(List.of(), reason);
        }
    }

    public static Plan allocate(List<Line> lines, List<Candidate> candidates, Rules rules) {
        if (candidates.isEmpty()) {
            return Plan.failed("No active warehouse delivers to the shipping region");
        }

        // 1. one warehouse for everything, best priority first
        for (Candidate c : candidates) {
            boolean coversAll = lines.stream().allMatch(l -> c.stockOf(l.productId()) >= l.quantity());
            if (coversAll) {
                return new Plan(lines.stream()
                        .map(l -> new Allocation(c.warehouseId(), l.productId(), l.quantity()))
                        .toList(), null);
            }
        }
        if (!rules.allowSplit()) {
            return Plan.failed("No single warehouse can fulfil the order and split shipments are disabled");
        }

        // 2. greedy split
        Map<UUID, Integer> remaining = new LinkedHashMap<>();
        lines.forEach(l -> remaining.merge(l.productId(), l.quantity(), Integer::sum));
        Map<UUID, Map<UUID, Integer>> stock = new HashMap<>();
        candidates.forEach(c -> stock.put(c.warehouseId(), new HashMap<>(c.available())));

        List<Allocation> result = new ArrayList<>();
        Set<UUID> used = new HashSet<>();

        while (remaining.values().stream().anyMatch(q -> q > 0)) {
            if (used.size() == rules.maxWarehouses()) {
                return Plan.failed("Order would need more than " + rules.maxWarehouses() + " warehouses");
            }
            Candidate best = null;
            int bestCoverage = 0;
            for (Candidate c : candidates) {          // already sorted by priority -> ties keep the better one
                if (used.contains(c.warehouseId())) continue;
                int coverage = coverage(remaining, stock.get(c.warehouseId()));
                if (coverage > bestCoverage) {
                    best = c;
                    bestCoverage = coverage;
                }
            }
            if (best == null) {
                return Plan.failed("Insufficient stock across all eligible warehouses");
            }
            Map<UUID, Integer> whStock = stock.get(best.warehouseId());
            for (var entry : remaining.entrySet()) {
                int take = Math.min(entry.getValue(), whStock.getOrDefault(entry.getKey(), 0));
                if (take > 0) {
                    result.add(new Allocation(best.warehouseId(), entry.getKey(), take));
                    entry.setValue(entry.getValue() - take);
                }
            }
            used.add(best.warehouseId());
        }
        return new Plan(result, null);
    }

    private static int coverage(Map<UUID, Integer> remaining, Map<UUID, Integer> whStock) {
        int units = 0;
        for (var e : remaining.entrySet()) {
            units += Math.min(e.getValue(), whStock.getOrDefault(e.getKey(), 0));
        }
        return units;
    }
}
