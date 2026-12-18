package com.paperflow.adapters.web;

import com.paperflow.systemstatus.SystemStatus;
import com.paperflow.systemstatus.ConfigurationOverview;
import com.paperflow.adapters.files.StorageInventory;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SystemStatusController {
    private final SystemStatus status;

    private final ConfigurationOverview configuration;
    private final StorageInventory storage;

    public SystemStatusController(SystemStatus status, ConfigurationOverview configuration, StorageInventory storage) {
        this.configuration = configuration;
        this.storage = storage;
        this.status = status;
    }

    @GetMapping("/api/configuration-overview")
    public ResponseEntity<ConfigurationOverview.Report> configuration() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(configuration.read());
    }

    @GetMapping("/api/storage-management")
    public ResponseEntity<StorageInventory.Report> storage() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(storage.check());
    }

    @GetMapping("/api/system-status")
    public ResponseEntity<SystemStatus.Report> refresh() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(status.refresh());
    }
}
