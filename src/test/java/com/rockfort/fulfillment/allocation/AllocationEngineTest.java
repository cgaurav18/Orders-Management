package com.rockfort.fulfillment.allocation;

import com.rockfort.fulfillment.allocation.AllocationEngine.Allocation;
import com.rockfort.fulfillment.allocation.AllocationEngine.Candidate;
import com.rockfort.fulfillment.allocation.AllocationEngine.Line;
import com.rockfort.fulfillment.allocation.AllocationEngine.Plan;
import com.rockfort.fulfillment.allocation.AllocationEngine.Rules;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AllocationEngineTest {

    static final UUID SHIRT = UUID.randomUUID();
    static final UUID MUG = UUID.randomUUID();
    static final UUID PUNE = UUID.randomUUID();
    static final UUID MUMBAI = UUID.randomUUID();
    static final UUID NASHIK = UUID.randomUUID();

    static final Rules SPLIT_OK = new Rules(true, 3);

    static Candidate wh(UUID id, int priority, Map<UUID, Integer> stock) {
        return new Candidate(id, id.toString().substring(0, 4), priority, stock);
    }

    @Test
    void prefersHighestPriorityWarehouseThatHasEverything() {
        var plan = AllocationEngine.allocate(
                List.of(new Line(SHIRT, 2), new Line(MUG, 1)),
                List.of(wh(PUNE, 10, Map.of(SHIRT, 5, MUG, 5)), wh(MUMBAI, 20, Map.of(SHIRT, 9, MUG, 9))),
                SPLIT_OK);

        assertThat(plan.success()).isTrue();
        assertThat(plan.warehouseCount()).isEqualTo(1);
        assertThat(plan.allocations()).allMatch(a -> a.warehouseId().equals(PUNE));
    }

    @Test
    void skipsPreferredWarehouseIfItCannotShipWholeOrder() {
        // Pune (priority 10) lacks mugs; Mumbai has everything -> single parcel from Mumbai beats a split
        var plan = AllocationEngine.allocate(
                List.of(new Line(SHIRT, 2), new Line(MUG, 1)),
                List.of(wh(PUNE, 10, Map.of(SHIRT, 5)), wh(MUMBAI, 20, Map.of(SHIRT, 9, MUG, 9))),
                SPLIT_OK);

        assertThat(plan.warehouseCount()).isEqualTo(1);
        assertThat(plan.allocations()).allMatch(a -> a.warehouseId().equals(MUMBAI));
    }

    @Test
    void splitsAcrossWarehousesWhenNoSingleOneSuffices() {
        var plan = AllocationEngine.allocate(
                List.of(new Line(SHIRT, 10)),
                List.of(wh(PUNE, 10, Map.of(SHIRT, 6)), wh(MUMBAI, 20, Map.of(SHIRT, 7))),
                SPLIT_OK);

        assertThat(plan.success()).isTrue();
        // greedy picks the warehouse covering most units first (Mumbai: 7), then Pune for the rest (3)
        assertThat(plan.allocations()).containsExactly(
                new Allocation(MUMBAI, SHIRT, 7), new Allocation(PUNE, SHIRT, 3));
    }

    @Test
    void failsWhenSplitDisabledAndNoSingleWarehouseFits() {
        var plan = AllocationEngine.allocate(
                List.of(new Line(SHIRT, 10)),
                List.of(wh(PUNE, 10, Map.of(SHIRT, 6)), wh(MUMBAI, 20, Map.of(SHIRT, 7))),
                new Rules(false, 3));

        assertThat(plan.success()).isFalse();
        assertThat(plan.failureReason()).contains("split shipments are disabled");
    }

    @Test
    void respectsMaxWarehousesPerOrder() {
        var plan = AllocationEngine.allocate(
                List.of(new Line(SHIRT, 9)),
                List.of(wh(PUNE, 10, Map.of(SHIRT, 3)), wh(MUMBAI, 20, Map.of(SHIRT, 3)), wh(NASHIK, 30, Map.of(SHIRT, 3))),
                new Rules(true, 2));

        assertThat(plan.success()).isFalse();
        assertThat(plan.failureReason()).contains("more than 2 warehouses");
    }

    @Test
    void failsWhenTotalStockIsInsufficient() {
        Plan plan = AllocationEngine.allocate(
                List.of(new Line(SHIRT, 20)),
                List.of(wh(PUNE, 10, Map.of(SHIRT, 6)), wh(MUMBAI, 20, Map.of(SHIRT, 7))),
                SPLIT_OK);

        assertThat(plan.success()).isFalse();
        assertThat(plan.failureReason()).contains("Insufficient stock");
    }

    @Test
    void failsWhenNoWarehouseServesTheRegion() {
        var plan = AllocationEngine.allocate(List.of(new Line(SHIRT, 1)), List.of(), SPLIT_OK);

        assertThat(plan.failureReason()).contains("No active warehouse");
    }
}
