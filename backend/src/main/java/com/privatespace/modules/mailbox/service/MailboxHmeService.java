package com.privatespace.modules.mailbox.service;

import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Alias;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.AppleAddressPage;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.ClaimRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.ConnectRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.ExportAddressesRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.GenerateRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.PoolAddressesRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Status;

import java.util.List;
import java.util.UUID;

public interface MailboxHmeService {
    boolean available();

    boolean directoryAvailable(int owner);

    Status status(int owner, int page, String filter, String query, String connectionId, String poolAccountId);

    AppleAddressPage appleAddresses(int owner, int page, String filter, boolean poolUsedOnly, String query, String connectionId);

    void syncAppleAddresses(int owner, String connectionId);

    void changeAppleAddress(int owner, String id, boolean delete, String connectionId, boolean removeFromPool);

    int removeFromPool(int owner, PoolAddressesRequest request);

    Alias claim(int owner, ClaimRequest request);

    int addToPool(int owner, PoolAddressesRequest request);

    int markUsed(int owner, PoolAddressesRequest request);

    List<String> exportAvailable(int owner, List<String> selectedAddresses, String poolAccountId);

    String exportAndMarkUsed(int owner, ExportAddressesRequest request);

    int markAvailableUsed(int owner, PoolAddressesRequest request);

    String connect(int owner, ConnectRequest request);

    void generate(int owner, GenerateRequest request, String connectionId);

    void retry(int owner, String connectionId);

    void cancelRetry(int owner, UUID id);
}
