package com.privatespace.modules.mindmap.controller;

import com.privatespace.modules.mindmap.dto.MindmapDtos.*;
import com.privatespace.modules.mindmap.service.MindmapService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/mindmaps")
public class MindmapController {
    private final MindmapService service;
    public MindmapController(MindmapService service) { this.service = service; }
    @GetMapping
    public Page list(@RequestParam(defaultValue = "mindmap") String kind, @RequestParam(defaultValue = "false") boolean deleted,
            @RequestParam(defaultValue = "") String query, @RequestParam(defaultValue = "1") int page) {
        return service.list(kind, deleted, query, page);
    }

    @GetMapping("/{id}")
    public Snapshot read(@PathVariable String id, @RequestParam(defaultValue = "mindmap") String kind) {
        return service.read(kind, id);
    }

    @PutMapping("/{id}")
    public Saved save(@PathVariable String id, @RequestParam(defaultValue = "mindmap") String kind,
            @RequestBody Write request, @RequestHeader("Idempotency-Key") String operation) {
        return service.save(kind, id, request, operation);
    }

    @PostMapping("/{id}/delete")
    public Saved delete(@PathVariable String id, @RequestParam(defaultValue = "mindmap") String kind,
            @RequestBody Version request, @RequestHeader("Idempotency-Key") String operation) {
        return service.deleted(kind, id, request, true, operation);
    }

    @PostMapping("/{id}/restore")
    public Saved restore(@PathVariable String id, @RequestParam(defaultValue = "mindmap") String kind,
            @RequestBody Version request, @RequestHeader("Idempotency-Key") String operation) {
        return service.deleted(kind, id, request, false, operation);
    }
}
