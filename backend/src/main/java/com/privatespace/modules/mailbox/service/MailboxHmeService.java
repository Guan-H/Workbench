package com.privatespace.modules.mailbox.service;

import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.AddToPoolRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Alias;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.ClaimRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.ConnectRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.GenerateRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Status;

public interface MailboxHmeService {
    boolean available();

    boolean directoryAvailable(int owner);

    Status status(int owner, int page, String filter);

    Alias claim(int owner, ClaimRequest request);

    int addToPool(int owner, AddToPoolRequest request);

    void connect(int owner, ConnectRequest request);

    void generate(int owner, GenerateRequest request);

    void retry(int owner);
}
