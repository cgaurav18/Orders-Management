package com.rockfort.fulfillment.chaos;

import com.rockfort.fulfillment.common.ApiException;
import com.rockfort.fulfillment.messaging.MessagingTopology;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@Tag(name = "Chaos (failure demo)")
@RestController
@RequestMapping("/api/v1/admin/chaos")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class ChaosController {

    public record ArmRequest(@NotNull CrashPoint crashPoint, String queue, @Min(1) @Max(5) Integer times) {
    }

    private final ChaosService chaos;

    public ChaosController(ChaosService chaos) {
        this.chaos = chaos;
    }

    @Operation(summary = "Make the next worker(s) crash hard at a given point",
            description = "Default queue: fulfillment.inventory-reservation. Requires CHAOS_ENABLED=true.")
    @PostMapping
    public Map<String, Object> arm(@Valid @RequestBody ArmRequest req) {
        requireEnabled();
        String queue = req.queue() == null ? MessagingTopology.Q_INVENTORY_RESERVATION : req.queue();
        int times = req.times() == null ? 1 : req.times();
        chaos.arm(req.crashPoint(), queue, times);
        return Map.of("armed", req.crashPoint() + "@" + queue, "times", times);
    }

    @GetMapping
    public Map<String, Object> status() {
        String armed = chaos.armedPoint();
        return Map.of("enabled", chaos.isEnabled(), "armed", armed == null ? "none" : armed);
    }

    @DeleteMapping
    public Map<String, Object> disarm() {
        chaos.disarm();
        return Map.of("armed", "none");
    }

    private void requireEnabled() {
        if (!chaos.isEnabled()) {
            throw ApiException.forbidden("Chaos testing is disabled (set CHAOS_ENABLED=true)");
        }
    }
}
