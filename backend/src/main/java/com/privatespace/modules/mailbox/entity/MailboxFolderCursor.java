package com.privatespace.modules.mailbox.entity;

public record MailboxFolderCursor(String remoteFolder, Long uidValidity, Long lastUid, String errorCode) {}
