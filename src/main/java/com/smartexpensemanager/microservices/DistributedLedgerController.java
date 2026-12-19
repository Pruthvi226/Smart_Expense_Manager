package com.smartexpensemanager.microservices;

import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import com.smartexpensemanager.util.SecurityUtil;

@RestController
@RequestMapping("/api/internal/v1/ledger")
@ConditionalOnProperty(name="app.distributed.role",havingValue="ledger")
public class DistributedLedgerController {
    private final DistributedLedgerService ledger;
    private final SecurityUtil identity;
    public DistributedLedgerController(DistributedLedgerService ledger, SecurityUtil identity) {
        this.ledger=ledger; this.identity=identity;
    }
    @GetMapping("/export")
    public Map<String,Object> export() { return ledger.export(identity.getCurrentUserId()); }

    public record Deletion(@NotNull @Positive Long userId) {}
    // The filter requires the dedicated deletion credential even though this
    // route does not have an end-user security context.
    @PostMapping("/deletion")
    public ResponseEntity<Void> deletion(@Valid @RequestBody Deletion event) {
        ledger.delete(event.userId());
        return ResponseEntity.noContent().build();
    }
}
