package com.privatespace.modules.mailbox.entity;

public record MailboxHmeConnection(int ownerId, String mailboxId, String region, String appleIdentity,
                                  String applePartition, byte[] credential, boolean needsAuth) {}
