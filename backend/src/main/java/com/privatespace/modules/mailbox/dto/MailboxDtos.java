package com.privatespace.modules.mailbox.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;

/** Public mailbox payloads, with no stored credential fields in any response. */
public final class MailboxDtos {
    private MailboxDtos() {}

    public record CreateRequest(@NotBlank @Size(max = 12) String provider,
                                @NotBlank @Size(max = 254) String email,
                                @NotBlank @Size(max = 1024) String credential,
                                @Size(max = 20) List<@NotBlank @Size(max = 254) String> aliases,
                                Boolean watchSpam) {
        @Override
        public String toString() {
            return "CreateRequest[mailbox credential redacted]";
        }
    }

    public record UpdateRequest(@Size(max = 1024) String credential,
                                @NotNull @Size(max = 20) List<@NotBlank @Size(max = 254) String> aliases,
                                Boolean watchSpam) {
        @Override
        public String toString() {
            return "UpdateRequest[mailbox credential redacted]";
        }
    }

    public record AccountResponse(String id, String provider, String email, List<String> aliases,
                                  boolean enabled, Instant lastCheckedAt, String connectionError,
                                  boolean watchSpam, boolean spamReady, String spamError) {}

    public record MonitorRequest(@NotNull Boolean listening) {}

    public record EnabledRequest(@NotNull Boolean enabled) {}

    public record StatusResponse(boolean listening, boolean credentialStorageReady, List<AccountResponse> accounts,
                                 MessageResponse latestCode, MessageResponse latestUnfilteredCode) {}

    public record MessageResponse(String id, Instant receivedAt, String sender, String subject, String recipient,
                                  List<String> recipients, String code, String sourceFolder) {}

    public record HistoryResponse(int page, int pageSize, long total, List<MessageResponse> items) {}

    public record DetailResponse(MessageResponse message, String body, String raw, String detailStatus,
                                 List<String> verificationLinks) {}
}
