package com.privatespace.modules.mailbox.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class MailboxHmeDtos {
    private MailboxHmeDtos() {}

    public record ConnectRequest(@NotBlank @Size(max = 36) String mailboxId,
                                 @NotBlank @Pattern(regexp = "global|china") String region,
                                 @NotBlank @Size(max = 16384) String cookie,
                                 UUID connectionId, @Size(max = 64) String displayName) {
        @Override
        public String toString() {
            return "ConnectRequest[Apple session redacted]";
        }
    }

    public record GenerateRequest(@NotBlank @Size(max = 64) String label, @Min(1) @Max(50) int count) {}

    public record ClaimRequest(@NotNull UUID requestId, @Size(max = 160) String note, String poolAccountId) {}

    public record PoolAddressesRequest(@NotNull @Size(min = 1, max = 1000)
                                  List<@NotBlank @Email @Size(max = 254) String> addresses, String poolAccountId) {}

    public record ExportAddressesRequest(@NotNull UUID requestId, @Size(min = 1, max = 1000)
                                         List<@NotBlank @Email @Size(max = 254) String> addresses, String poolAccountId) {}

    public record RemovedFromPool(int removed) {}
    public record AddedToPool(int added) {}
    public record MarkedUsed(int marked) {}

    public record Job(String id, String label, int requestedCount, int completedCount, String state,
                      String error, Instant nextAttemptAt) {}

    public record Alias(String address, String mailboxId, Instant createdAt, String poolState,
                        Instant claimedAt, String claimNote, Instant consumedAt, String consumptionSource, String poolAccountId) {}

    public record Connection(String id, String mailboxId, String region, String displayName, boolean needsAuth) {}

    public record Status(boolean available, String mailboxId, String region, boolean needsAuth,
                         String connectionId, List<Connection> connections,
                         List<String> historicalAccountIds, Job latestJob, List<Alias> addresses, int page, int total, int availableCount) {}

    public record AppleAddress(String id, String address, String label, String note, String forwardTo,
                               Long createdAt, String state, boolean poolUsed) {}

    public record AppleAddressPage(List<AppleAddress> items, int page, int total, int pageSize) {}
}
