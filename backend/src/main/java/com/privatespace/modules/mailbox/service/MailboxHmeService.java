package com.privatespace.modules.mailbox.service;

import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Alias;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.ClaimRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.ConnectRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.GenerateRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.PoolAddressesRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Status;

import java.util.List;

public interface MailboxHmeService {
    boolean available();

    boolean directoryAvailable(int owner);

    Status status(int owner, int page, String filter);

    Alias claim(int owner, ClaimRequest request);

    int addToPool(int owner, PoolAddressesRequest request);

    int markUsed(int owner, PoolAddressesRequest request);

    List<String> exportAvailable(int owner, List<String> selectedAddresses);

    void connect(int owner, ConnectRequest request);

    void generate(int owner, GenerateRequest request);

    void retry(int owner);
}
