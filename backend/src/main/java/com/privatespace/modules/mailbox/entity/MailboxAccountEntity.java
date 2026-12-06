package com.privatespace.modules.mailbox.entity;

import java.time.LocalDateTime;

public record MailboxAccountEntity(String id, int ownerId, String provider, String email, String aliases,
                                   byte[] credential, boolean enabled, long revision, long uidValidity,
                                   long lastUid, LocalDateTime lastCheckedAt, String connectionError,
                                   boolean watchSpam, String spamFolder, Long spamUidValidity, Long spamLastUid,
                                   String spamError, boolean syncAllFolders, boolean includeFolderHistory,
                                   String folderDiscoveryError, String backfillState, String backfillError, LocalDateTime createdAt,
                                   boolean monitorSelected, boolean backfillLatest, LocalDateTime localClearedAt) {
    public boolean backfilling() {
        return "running".equals(backfillState);
    }
}
