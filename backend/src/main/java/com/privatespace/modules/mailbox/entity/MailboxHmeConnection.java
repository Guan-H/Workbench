package com.privatespace.modules.mailbox.entity;

public record MailboxHmeConnection(int ownerId, String id, String mailboxId, String region, String appleIdentity,
                                  String applePartition, byte[] credential, String displayName, boolean needsAuth) {}
