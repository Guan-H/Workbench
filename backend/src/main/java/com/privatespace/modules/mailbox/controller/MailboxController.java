package com.privatespace.modules.mailbox.controller;

import com.privatespace.modules.auth.service.AuthService;
import com.privatespace.modules.mailbox.dto.MailboxDtos.AccountResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.AccountMonitorRequest;
import com.privatespace.modules.mailbox.dto.MailboxDtos.CreateRequest;
import com.privatespace.modules.mailbox.dto.MailboxDtos.DeleteMessagesRequest;
import com.privatespace.modules.mailbox.dto.MailboxDtos.DeleteMessagesResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.DetailResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.EnabledRequest;
import com.privatespace.modules.mailbox.dto.MailboxDtos.HistoryResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.MonitorRequest;
import com.privatespace.modules.mailbox.dto.MailboxDtos.SeenArrivalRequest;
import com.privatespace.modules.mailbox.dto.MailboxDtos.RemoveAccountsRequest;
import com.privatespace.modules.mailbox.dto.MailboxDtos.StatusResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.UpdateRequest;
import com.privatespace.modules.mailbox.service.MailboxService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

/** Mail is only available to authenticated workspace sessions, using the account ID from that session. */
@RestController
@RequestMapping("/api/v1/mailbox")
public class MailboxController {
    private final AuthService auth;
    private final MailboxService mailbox;

    public MailboxController(AuthService auth, MailboxService mailbox) {
        this.auth = auth;
        this.mailbox = mailbox;
    }

    @GetMapping
    public StatusResponse status(Principal principal, @RequestParam(required = false) String accountId,
                                 @RequestParam(required = false) String recipient) {
        return mailbox.status(owner(principal), accountId, recipient);
    }

    @PostMapping("/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    public AccountResponse add(Principal principal, @Valid @RequestBody CreateRequest request) {
        return mailbox.add(owner(principal), request);
    }

    @PutMapping("/accounts/{id}")
    public AccountResponse edit(Principal principal, @PathVariable String id, @Valid @RequestBody UpdateRequest request) {
        return mailbox.edit(owner(principal), id, request);
    }

    @PostMapping("/accounts/{id}/test")
    public AccountResponse test(Principal principal, @PathVariable String id) {
        return mailbox.test(owner(principal), id);
    }

    @PatchMapping("/accounts/{id}")
    public AccountResponse enabled(Principal principal, @PathVariable String id, @Valid @RequestBody EnabledRequest request) {
        return mailbox.setEnabled(owner(principal), id, request.enabled());
    }

    @PutMapping("/accounts/{id}/seen-arrival")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markArrivalSeen(Principal principal, @PathVariable String id, @Valid @RequestBody SeenArrivalRequest request) {
        mailbox.markArrivalSeen(owner(principal), id, request.messageId());
    }

    @DeleteMapping("/accounts/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(Principal principal, @PathVariable String id, @RequestParam(defaultValue = "false") boolean deleteHistory) {
        mailbox.remove(owner(principal), id, deleteHistory);
    }

    @PostMapping("/accounts/batch-remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeAccounts(Principal principal, @Valid @RequestBody RemoveAccountsRequest request) {
        mailbox.removeAccounts(owner(principal), request.ids(), Boolean.TRUE.equals(request.deleteHistory()));
    }

    @DeleteMapping("/accounts/{id}/messages")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clearLocalMessages(Principal principal, @PathVariable String id) {
        mailbox.clearLocalMessages(owner(principal), id);
    }

    @PostMapping("/accounts/{id}/backfill")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void backfill(Principal principal, @PathVariable String id) {
        mailbox.backfill(owner(principal), id, false);
    }

    @PostMapping("/accounts/{id}/backfill/latest")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void backfillLatest(Principal principal, @PathVariable String id) {
        mailbox.backfill(owner(principal), id, true);
    }

    @PutMapping("/monitor")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void listen(Principal principal, @Valid @RequestBody MonitorRequest request) {
        mailbox.setListening(owner(principal), request.listening(), request.accountId(), Boolean.TRUE.equals(request.resumeScope()));
    }

    @PutMapping("/accounts/{id}/monitor")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void listenToAccount(Principal principal, @PathVariable String id, @Valid @RequestBody AccountMonitorRequest request) {
        mailbox.setAccountListening(owner(principal), id, request.listening());
    }

    @PostMapping("/refresh")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void refresh(Principal principal, @RequestParam(required = false) String accountId) {
        mailbox.refresh(owner(principal), accountId);
    }

    @GetMapping("/messages")
    public HistoryResponse history(Principal principal, @RequestParam(required = false) String accountId,
                                   @RequestParam(required = false) String recipient,
                                   @RequestParam(required = false) String folder,
                                   @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "10") int pageSize) {
        return mailbox.history(owner(principal), accountId, recipient, folder, page, pageSize);
    }

    @GetMapping("/messages/{id}")
    public DetailResponse message(Principal principal, @PathVariable long id,
                                  @RequestParam(defaultValue = "true") boolean includeSource, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return mailbox.detail(owner(principal), id, includeSource);
    }

    @PostMapping("/messages/batch-delete")
    public DeleteMessagesResponse deleteMessages(Principal principal, @Valid @RequestBody DeleteMessagesRequest request) {
        return new DeleteMessagesResponse(mailbox.deleteMessages(owner(principal), request.ids()));
    }

    private int owner(Principal principal) {
        return auth.requireAccountId(principal.getName());
    }
}
