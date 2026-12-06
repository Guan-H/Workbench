package com.privatespace.modules.mailbox.entity;

import java.time.LocalDateTime;

public record MailboxMessageEntity(long id, LocalDateTime receivedAt, String sender, String subject,
                                   String recipient, String recipients, String code, String sourceFolder, String remoteFolder,
                                   String hiddenRecipient, String body, byte[] rawMessage, String detailStatus, String verificationLinks) {}
