package com.privatespace.modules.mailbox.service;

import com.privatespace.modules.mailbox.dto.MailboxDtos.AccountResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.CreateRequest;
import com.privatespace.modules.mailbox.dto.MailboxDtos.DetailResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.HistoryResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.StatusResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.UpdateRequest;

import java.util.List;

public interface MailboxService {
    StatusResponse status(int owner, String accountId, String recipient);
    AccountResponse add(int owner, CreateRequest request);
    AccountResponse edit(int owner, String id, UpdateRequest request);
    AccountResponse test(int owner, String id);
    AccountResponse setEnabled(int owner, String id, boolean enabled);
    void markArrivalSeen(int owner, String id, long messageId);
    void remove(int owner, String id, boolean deleteHistory);
    void removeAccounts(int owner, List<String> ids, boolean deleteHistory);
    void clearLocalMessages(int owner, String id);
    int deleteMessages(int owner, List<String> ids);
    void backfill(int owner, String id, boolean latest);
    void setListening(int owner, boolean listening, String accountId, boolean resumeScope);
    void setAccountListening(int owner, String id, boolean listening);
    void refresh(int owner, String accountId);
    HistoryResponse history(int owner, String accountId, String recipient, String folder, int page, int pageSize);
    DetailResponse detail(int owner, long id, boolean includeSource);
}
