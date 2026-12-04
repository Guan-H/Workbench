package com.privatespace.modules.mailbox.entity;

public record MailboxMonitorEntity(int ownerId, boolean listening, long generation) {}
