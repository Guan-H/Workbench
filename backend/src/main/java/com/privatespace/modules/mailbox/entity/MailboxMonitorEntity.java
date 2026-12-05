package com.privatespace.modules.mailbox.entity;

public record MailboxMonitorEntity(int ownerId, boolean listening, long generation, boolean selectedOnly) {
    public boolean includes(MailboxAccountEntity account) {
        return !selectedOnly || account.monitorSelected();
    }
}
