package com.promptlab.models;

import com.promptlab.auth.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
@Tag(name = "Model registry and pricing")
public class ModelController {
    private final ModelRegistryService service;
    private final ModelDiscoveryService discovery;
    private final PricingSource pricingSource;
    private final ModelHealthService healthService;

    public ModelController(ModelRegistryService service, ModelDiscoveryService discovery, PricingSource pricingSource,
                           ModelHealthService healthService) {
        this.service = service;
        this.discovery = discovery;
        this.pricingSource = pricingSource;
        this.healthService = healthService;
    }

    /** Usable models only (enabled and offered by the current API keys) unless includeDisabled=true. */
    @GetMapping("/models")
    public List<ModelInfo> list(@RequestParam(defaultValue = "false") boolean includeDisabled) {
        return service.list(!includeDisabled);
    }

    /** Result of the last "models from API keys" sync (startup or the Refresh button); 204 if none ran yet. */
    @GetMapping("/models/sync")
    public org.springframework.http.ResponseEntity<ModelDiscoveryService.SyncResult> lastSync() {
        return discovery.last().map(org.springframework.http.ResponseEntity::ok)
                .orElseGet(() -> org.springframework.http.ResponseEntity.noContent().build());
    }

    /** Asks each provider which models the configured key can use and updates the registry. */
    @PostMapping("/models/sync")
    @PreAuthorize("hasRole('ADMIN')")
    public ModelDiscoveryService.SyncResult sync() { return discovery.sync(); }

    @GetMapping("/models/{id}")
    public ModelInfo get(@PathVariable long id) { return service.get(id); }

    @PostMapping("/models")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public ModelInfo create(@RequestBody ModelRegistryService.ModelUpsert r) { return service.create(r); }

    @PatchMapping("/models/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ModelInfo update(@PathVariable long id, @RequestBody ModelRegistryService.ModelUpsert r) { return service.update(id, r); }

    @GetMapping("/models/{id}/pricing")
    public List<Pricing> pricing(@PathVariable long id) { return service.pricingHistory(id); }

    @PostMapping("/models/{id}/pricing")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public Pricing addPricing(@PathVariable long id, @RequestBody ModelRegistryService.PricingCreate p) { return service.addPricing(id, p); }

    @GetMapping("/providers")
    public List<Map<String, Object>> providers() { return service.providers(); }

    @PatchMapping("/providers/{code}")
    @PreAuthorize("hasRole('ADMIN')")
    public List<Map<String, Object>> setProvider(@PathVariable String code, @RequestBody Map<String, Boolean> body) {
        service.setProviderEnabled(code, Boolean.TRUE.equals(body.get("enabled")));
        return service.providers();
    }

    @PostMapping("/pricing/litellm/preview")
    @PreAuthorize("hasRole('ADMIN')")
    public PricingSource.PreviewResult previewLiteLlm(@RequestBody(required = false) PricingSource.PreviewRequest r) {
        return pricingSource.preview(r == null || !Boolean.FALSE.equals(r.refreshRemote()));
    }

    @PostMapping("/pricing/litellm/import")
    @PreAuthorize("hasRole('ADMIN')")
    public PricingSource.ImportResult importLiteLlm(@RequestBody(required = false) PricingSource.ImportRequest r) {
        return pricingSource.applyImport(r);
    }

    @PostMapping("/models/health-check")
    @PreAuthorize("hasRole('ADMIN')")
    public ModelHealthService.HealthCheckReport healthCheck(@RequestBody(required = false) ModelHealthService.HealthCheckRequest r) {
        return healthService.check(CurrentUser.get(), r);
    }
}
