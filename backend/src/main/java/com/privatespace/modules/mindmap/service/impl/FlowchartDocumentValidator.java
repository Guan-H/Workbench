package com.privatespace.modules.mindmap.service.impl;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import com.privatespace.common.exception.ApiException;
import tools.jackson.databind.JsonNode;

/** Validates the portable Workbench shape instead of accepting arbitrary canvas-library data. */
final class FlowchartDocumentValidator {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Set<String> SHAPES = Set.of("start", "end", "step", "decision");
    private static final Set<String> PORTS = Set.of("top", "right", "bottom", "left");
    private static final Set<String> AXES = Set.of("x", "y");
    private static final int COORDINATE_LIMIT = 20000;

    private FlowchartDocumentValidator() {}

    static ApiException invalid() {
        return new ApiException(400, "INVALID_FLOWCHART", "流程图 JSON 无效。请检查节点类型、连线端点及走线位置。");
    }

    static void validate(JsonNode document) {
        fields(document, Set.of("format", "schemaVersion", "nodes", "edges"));
        if (!text(document.path("format"), Set.of("workbench-flowchart")) ||
                !document.path("schemaVersion").isIntegralNumber() || !document.path("schemaVersion").canConvertToInt()
                || document.path("schemaVersion").asInt() != 1) throw invalid();
        JsonNode nodes = document.path("nodes");
        JsonNode edges = document.path("edges");
        if (!nodes.isArray() || nodes.size() > 300 || !edges.isArray() || edges.size() > 600) throw invalid();

        Set<String> nodeIds = new HashSet<>();
        for (JsonNode node : nodes) {
            fields(node, Set.of("id", "shape", "label", "x", "y"));
            if (!nodeIds.add(id(node.path("id"))) || !text(node.path("shape"), SHAPES)
                    || !label(node.path("label"), 300) || !coordinate(node.path("x")) || !coordinate(node.path("y"))) {
                throw invalid();
            }
        }
        Set<String> edgeIds = new HashSet<>();
        for (JsonNode edge : edges) {
            fields(edge, Set.of("id", "source", "sourcePort", "target", "targetPort", "label", "route"));
            String source = id(edge.path("source")), target = id(edge.path("target"));
            if (!edgeIds.add(id(edge.path("id"))) || !nodeIds.contains(source) || !nodeIds.contains(target)
                    || source.equals(target) || !text(edge.path("sourcePort"), PORTS)
                    || !text(edge.path("targetPort"), PORTS) || !label(edge.path("label"), 120)) throw invalid();
            if (edge.has("route")) {
                var route = edge.get("route");
                fields(route, Set.of("axis", "coordinate"));
                if (!text(route.path("axis"), AXES) || !coordinate(route.path("coordinate"))) throw invalid();
            }
        }
    }

    private static String id(JsonNode value) {
        if (!value.isString() || !ID.matcher(value.asString()).matches()) throw invalid();
        return value.asString();
    }

    private static boolean text(JsonNode value, Set<String> choices) {
        return value.isString() && choices.contains(value.asString());
    }

    private static boolean label(JsonNode value, int max) {
        return value.isString() && value.asString().length() <= max;
    }

    private static boolean coordinate(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToInt() && Math.abs((long) value.asInt()) <= COORDINATE_LIMIT;
    }

    private static void fields(JsonNode value, Set<String> allowed) {
        if (!value.isObject() || !allowed.containsAll(value.propertyNames())) throw invalid();
    }
}
