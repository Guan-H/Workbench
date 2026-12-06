package com.privatespace.modules.mailbox.service;

import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.ConnectRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.GenerateRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Status;

public interface MailboxHmeService {
    boolean available();

    Status status(int owner, int page);

    void connect(int owner, ConnectRequest request);

    void generate(int owner, GenerateRequest request);

    void retry(int owner);
}
