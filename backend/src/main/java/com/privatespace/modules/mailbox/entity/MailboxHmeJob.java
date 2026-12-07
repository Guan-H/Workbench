package com.privatespace.modules.mailbox.entity;

import java.time.LocalDateTime;

public record MailboxHmeJob(String id, int ownerId, String mailboxId, String appleIdentity, String region, String label, int requestedCount,
                           int completedCount, String state, String error, String candidate, boolean reserveStarted,
                           int failures, int rateLimitDelaySeconds, LocalDateTime nextAttemptAt, String leaseToken) {}
