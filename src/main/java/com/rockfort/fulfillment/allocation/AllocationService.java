package com.rockfort.fulfillment.allocation;

import com.rockfort.fulfillment.identity.Organization;
import com.rockfort.fulfillment.inventory.Inventory;
import com.rockfort.fulfillment.inventory.InventoryRepository;
import com.rockfort.fulfillment.order.Order;
import com.rockfort.fulfillment.order.OrderItem;
import com.rockfort.fulfillment.warehouse.Warehouse;
import com.rockfort.fulfillment.warehouse.WarehouseRepository;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Loads the engine's input from the database (eligible warehouses + stock snapshot). */
@Service
public class AllocationService {

    private final WarehouseRepository warehouses;
    private final InventoryRepository inventory;

    public AllocationService(WarehouseRepository warehouses, InventoryRepository inventory) {
        this.warehouses = warehouses;
        this.inventory = inventory;
    }

    public AllocationEngine.Plan plan(Order order, Organization org) {
        // eligible = ACTIVE and delivers to the order's region; already sorted by priority
        List<Warehouse> eligible = warehouses.findByOrganizationIdOrderByPriorityAscCodeAsc(org.getId()).stream()
                .filter(w -> w.getStatus() == Warehouse.Status.ACTIVE)
                .filter(w -> w.getDeliveryRegions().contains(order.getShippingRegion()))
                .toList();

        Set<UUID> productIds = order.getItems().stream().map(OrderItem::getProductId).collect(Collectors.toSet());
        Map<UUID, Map<UUID, Integer>> stockByWarehouse = new HashMap<>();
        for (Inventory row : inventory.findByOrganizationIdAndProductIdIn(org.getId(), productIds)) {
            stockByWarehouse.computeIfAbsent(row.getWarehouseId(), k -> new HashMap<>())
                    .put(row.getProductId(), row.getAvailable());
        }

        List<AllocationEngine.Candidate> candidates = eligible.stream()
                .map(w -> new AllocationEngine.Candidate(w.getId(), w.getCode(), w.getPriority(),
                        stockByWarehouse.getOrDefault(w.getId(), Map.of())))
                .toList();
        List<AllocationEngine.Line> lines = order.getItems().stream()
                .map(i -> new AllocationEngine.Line(i.getProductId(), i.getQuantity()))
                .toList();

        return AllocationEngine.allocate(lines, candidates,
                new AllocationEngine.Rules(org.isAllowSplitShipments(), org.getMaxSplitWarehouses()));
    }
}
