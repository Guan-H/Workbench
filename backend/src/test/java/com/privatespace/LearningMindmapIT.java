package com.privatespace;

import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.assertThat;

/** Targeted real HTTP/MySQL/Chrome verification, including an actual application restart. */
class LearningMindmapIT {
    @TempDir Path directory;
    private int frontendPort;
    private final String setup = UUID.randomUUID().toString();
    private final String password = UUID.randomUUID() + "!aB9";
    private final Path output = Path.of("../frontend/test-results/learning-mindmap-" + UUID.randomUUID()).toAbsolutePath().normalize();

    void polishesMindmapInteractions() throws Exception {
        verifyCanvas("ux");
    }

    void persistsFlowchartInteractions() throws Exception {
        verifyCanvas("flowchart");
    }

    private void verifyCanvas(String phase) throws Exception {
        String url = System.getenv("IT_DB_URL");
        if (url == null || !url.matches("jdbc:mysql://[^/]+/private_space_it(?:\\?.*)?")) throw new IllegalStateException("Isolated private_space_it required");
        try (var socket = new ServerSocket(0)) { frontendPort = socket.getLocalPort(); }
        Files.createDirectories(output);
        try (var context = start()) { browser(context, phase); }
    }

    @Test
    void persistsDiagramsAndMovesExistingLearningWithoutLosingSources() throws Exception {
        String url = System.getenv("IT_DB_URL");
        if (url == null || !url.matches("jdbc:mysql://[^/]+/private_space_it(?:\\?.*)?")) throw new IllegalStateException("Isolated private_space_it required");
        try (var socket = new ServerSocket(0)) { frontendPort = socket.getLocalPort(); }
        Files.createDirectories(output);
        try (var context = start()) {
            browser(context, "write");
            var jdbc = context.getBean(JdbcTemplate.class);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mind_map", Integer.class)).isGreaterThanOrEqualTo(12);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mind_map_operation", Integer.class)).isGreaterThan(12);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM english_batch", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM note_file", Integer.class)).isZero();
        }
        try (var context = start()) { browser(context, "restart"); }
    }
    private ConfigurableApplicationContext start() throws Exception {
        var properties = new HashMap<String,Object>();
        properties.put("spring.datasource.url", System.getenv("IT_DB_URL"));
        properties.put("spring.datasource.username", System.getenv("IT_DB_USERNAME"));
        properties.put("spring.datasource.password", System.getenv("IT_DB_PASSWORD"));
        properties.put("private-space.storage.path", Files.createDirectories(directory.resolve("objects")).toString());
        properties.put("private-space.allowed-origins", "http://127.0.0.1:" + frontendPort);
        properties.put("private-space.setup-token", setup);
        properties.put("private-space.office.enabled", "false");
        properties.put("private-space.retention.enabled", "false");
        properties.put("private-space.vault-retention.enabled", "false");
        properties.put("server.port", "0");
        return new SpringApplicationBuilder(PrivateSpaceApplication.class).initializers(context -> context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("learning-mindmap-it", properties))).run();
    }
    private void browser(ConfigurableApplicationContext context, String phase) throws Exception {
        int port = ((ServletWebServerApplicationContext)context).getWebServer().getPort();
        String script = switch (phase) {
            case "ux" -> "check-mindmap-ux.mjs";
            case "flowchart" -> "check-flowchart-ux.mjs";
            default -> "check-learning-mindmap.mjs";
        };
        var builder = new ProcessBuilder("node", "scripts/" + script, phase).directory(Path.of("../frontend").toFile()).inheritIO();
        builder.environment().put("FEATURE_BACKEND", "http://127.0.0.1:" + port);
        builder.environment().put("FEATURE_PORT", Integer.toString(frontendPort));
        builder.environment().put("FEATURE_OUTPUT", output.toString());
        builder.environment().put("FEATURE_SETUP", setup);
        builder.environment().put("FEATURE_PASSWORD", password);
        Process process = builder.start();
        if (!process.waitFor(240, TimeUnit.SECONDS)) { process.destroyForcibly(); throw new IllegalStateException("Browser check timed out: " + output); }
        assertThat(process.exitValue()).as("Artifacts %s", output).isZero();
    }
}
