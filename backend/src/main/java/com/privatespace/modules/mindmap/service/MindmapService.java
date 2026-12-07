package com.privatespace.modules.mindmap.service;

import com.privatespace.modules.mindmap.dto.MindmapDtos.*;

public interface MindmapService {
    Page list(String kind, boolean deleted, String query, int page);
    Snapshot read(String kind, String id);
    Saved save(String kind, String id, Write request, String operation);
    Saved deleted(String kind, String id, Version request, boolean deleted, String operation);
}
