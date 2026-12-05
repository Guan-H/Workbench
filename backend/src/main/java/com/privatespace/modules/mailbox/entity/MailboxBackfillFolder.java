package com.privatespace.modules.mailbox.entity;

public record MailboxBackfillFolder(String path, MailFolder source, long uidValidity, long lastUid, long targetUid) {}
