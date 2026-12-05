package com.privatespace.modules.mailbox.entity;

public record MailboxMonitorEntity(int ownerId, boolean listening, long generation, String focusedAccountId) {
    public boolean includes(String accountId) {
        return focusedAccountId == null || focusedAccountId.equals(accountId);
    }
}
