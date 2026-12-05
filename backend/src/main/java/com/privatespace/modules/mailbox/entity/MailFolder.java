package com.privatespace.modules.mailbox.entity;

/** User-facing sources. Remote folder paths may differ by provider and display language. */
public enum MailFolder {
    INBOX("inbox"),
    SPAM("spam"),
    OTHER("other");

    private final String id;

    MailFolder(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }
}
