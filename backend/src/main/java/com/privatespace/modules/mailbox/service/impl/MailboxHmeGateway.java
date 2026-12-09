package com.privatespace.modules.mailbox.service.impl;

import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.AppleAddress;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
final class MailboxHmeGateway {
    private static final Set<String> INTERNAL_HOSTS = Set.of("icloud-generator", "127.0.0.1");
    private static final Set<String> WORKER_ERRORS = Set.of("rate_limited", "auth_required", "unavailable",
            "maildomain_unavailable", "region_mismatch");
    private static final int MAX_RESPONSE = 8192;
    private static final int MAX_DIRECTORY_RESPONSE = 4 * 1024 * 1024;

    private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper json;
    private final URI endpoint;
    private final String token;

    MailboxHmeGateway(ObjectMapper json,
                      @Value("${PRIVATE_SPACE_HME_GENERATOR_URL:}") String url,
                      @Value("${PRIVATE_SPACE_HME_GENERATOR_TOKEN:}") String token) {
        this.json = json;
        this.token = token.strip();
        URI address = URI.create(url);
        endpoint = "http".equals(address.getScheme()) && address.getHost() != null && INTERNAL_HOSTS.contains(address.getHost())
                && address.getPort() > 0 && address.getUserInfo() == null && address.getRawQuery() == null
                && address.getRawFragment() == null && address.getRawPath().isEmpty() ? address : null;
    }

    boolean ready() {
        return endpoint != null && token.matches("[A-Za-z0-9_-]{32,128}");
    }

    Account account(String region, String cookie) {
        var result = send("/account", Map.of("region", region, "cookie", cookie));
        String identity = result.path("identity").asString();
        String partition = result.path("partition").asString();
        if (!identity.matches("[0-9]{1,32}") || !partition.matches("[0-9]{1,4}")) throw unavailable();
        return new Account(identity, partition);
    }

    String generate(String region, String partition, String cookie) {
        String address = send("/generate", Map.of("region", region, "partition", partition, "cookie", cookie))
                .path("address").asString();
        if (address.length() > 254 || !address.matches("[!-~]+@[A-Za-z0-9.-]+")) throw unavailable();
        return address;
    }

    boolean lookup(String region, String partition, String cookie, String address) {
        return send("/lookup", Map.of("region", region, "partition", partition, "cookie", cookie, "address", address))
                .path("found").asBoolean();
    }

    void reserve(String region, String partition, String cookie, String address, String label) {
        if (!send("/reserve", Map.of("region", region, "partition", partition, "cookie", cookie,
                "address", address, "label", label)).path("reserved").asBoolean()) throw unavailable();
    }

    List<AppleAddress> directory(String region, String partition, String cookie) {
        var entries = send("/directory", Map.of("region", region, "partition", partition, "cookie", cookie))
                .path("items");
        if (!entries.isArray()) throw unavailable();
        var aliases = new ArrayList<AppleAddress>();
        var identifiers = new HashSet<String>();
        for (var entry : entries) {
            String id = entry.path("id").asString();
            String address = entry.path("address").asString();
            String state = entry.path("state").asString();
            if (!id.matches("[A-Za-z0-9_-]{1,128}") || !identifiers.add(id) || address.length() > 254
                    || !address.matches("[!-~]+@[A-Za-z0-9.-]+") || !(state.equals("active") || state.equals("inactive"))) {
                throw unavailable();
            }
            aliases.add(new AppleAddress(id, address, entry.path("label").asString(), entry.path("note").asString(),
                    entry.path("forwardTo").asString(), entry.path("createdAt").isIntegralNumber() ? entry.path("createdAt").asLong() : null,
                    state, false));
        }
        return aliases;
    }

    void changeAddress(String region, String partition, String cookie, String identity, String id, boolean delete) {
        if (!send(delete ? "/delete" : "/deactivate", Map.of("region", region, "partition", partition,
                "cookie", cookie, "identity", identity, "anonymousId", id)).path("changed").asBoolean()) throw unavailable();
    }

    private JsonNode send(String path, Map<String, String> body) {
        if (!ready()) throw unavailable();
        var request = HttpRequest.newBuilder(endpoint.resolve(path)).timeout(Duration.ofSeconds(path.equals("/account") ? 28 : 18))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
        try {
            var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (var stream = response.body()) {
                if (response.statusCode() != 200) throw unavailable();
                int limit = path.equals("/directory") ? MAX_DIRECTORY_RESPONSE : MAX_RESPONSE;
                byte[] bytes = stream.readNBytes(limit + 1);
                if (bytes.length > limit) throw unavailable();
                var data = json.readTree(bytes);
                if (data == null || !data.isObject()) throw unavailable();
                if (!data.has("error")) return data;
                String error = data.path("error").asString();
                if (!WORKER_ERRORS.contains(error)) throw unavailable();
                throw new Failure(error, data.path("retryAfter").asInt(0));
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | tools.jackson.core.JacksonException ignored) {
            throw unavailable();
        }
    }

    private static Failure unavailable() {
        return new Failure("upstream_unavailable", 0);
    }

    record Account(String identity, String partition) {}

    static final class Failure extends RuntimeException {
        private final int retryAfter;

        Failure(String code, int retryAfter) {
            super(code);
            this.retryAfter = retryAfter;
        }

        int retryAfter() {
            return retryAfter;
        }
    }
}
