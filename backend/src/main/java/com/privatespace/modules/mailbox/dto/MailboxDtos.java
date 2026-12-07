package com.privatespace.modules.mailbox.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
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
                                Boolean watchSpam, Boolean includeHistory, Boolean syncAllFolders) {
        @Override
        public String toString() {
            return "CreateRequest[mailbox credential redacted]";
        }
    }

    public record UpdateRequest(@Size(max = 1024) String credential,
                                @NotNull @Size(max = 20) List<@NotBlank @Size(max = 254) String> aliases,
                                Boolean watchSpam, Boolean syncAllFolders) {
        @Override
        public String toString() {
            return "UpdateRequest[mailbox credential redacted]";
        }
    }

    public record AccountResponse(String id, String provider, String email, List<String> aliases,
                                  boolean enabled, Instant lastCheckedAt, String connectionError,
                                  boolean watchSpam, boolean spamReady, String spamError, boolean syncAllFolders, String folderDiscoveryError,
                                  String backfillState, String backfillError, boolean backfillLatest) {}

    public record FolderResponse(String path, String source, String error) {}

    public record MonitorRequest(@NotNull Boolean listening, @Size(max = 36) String accountId, Boolean resumeScope) {}

    public record AccountMonitorRequest(@NotNull Boolean listening) {}

    public record EnabledRequest(@NotNull Boolean enabled) {}

    public record SeenArrivalRequest(@NotNull @Positive Long messageId) {}

    public record RemoveAccountsRequest(@NotNull @Size(min = 1, max = 1000) List<@NotBlank @Size(max = 36) String> ids,
                                        Boolean deleteHistory) {}

    public record DeleteMessagesRequest(
            @NotNull @Size(min = 1, max = 1000) List<@NotBlank @Pattern(regexp = "[1-9][0-9]{0,18}") String> ids) {}

    public record DeleteMessagesResponse(int deleted) {}

    public record NewArrival(String accountId, String messageId) {}

    public record StatusResponse(boolean listening, String focusedAccountId, boolean credentialStorageReady, List<AccountResponse> accounts,
                                 MessageResponse latestCode, MessageResponse latestUnfilteredCode, List<FolderResponse> folders,
                                 List<NewArrival> newArrivals, MessageResponse latestMessage, MessageResponse latestArrival,
                                 boolean selectedOnly, List<String> selectedAccountIds, boolean hideMyEmailAvailable) {}

    public record MessageResponse(String id, Instant receivedAt, String sender, String subject, String recipient,
                                  List<String> recipients, String code, String sourceFolder, String remoteFolder, String hiddenRecipient) {}

    public record HistoryResponse(int page, int pageSize, long total, List<MessageResponse> items) {}

    public record DetailResponse(MessageResponse message, String body, String bodyHtml, String raw, String detailStatus,
                                 List<String> verificationLinks) {}
}
