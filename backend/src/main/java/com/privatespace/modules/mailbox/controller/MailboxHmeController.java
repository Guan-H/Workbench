package com.privatespace.modules.mailbox.controller;

import com.privatespace.modules.auth.service.AuthService;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.AddToPoolRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.AddedToPool;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Alias;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.ClaimRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.ConnectRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.GenerateRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Status;
import com.privatespace.modules.mailbox.service.MailboxHmeService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

@RestController
@RequestMapping("/api/v1/mailbox/hide-my-email")
public class MailboxHmeController {
    private final AuthService auth;
    private final MailboxHmeService hme;

    public MailboxHmeController(AuthService auth, MailboxHmeService hme) {
        this.auth = auth;
        this.hme = hme;
    }

    @GetMapping
    public Status status(Principal principal, @RequestParam(defaultValue = "1") int page,
                         @RequestParam(defaultValue = "all") String filter, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return hme.status(owner(principal), page, filter);
    }

    @PostMapping("/pool/claim")
    public Alias claim(Principal principal, @Valid @RequestBody ClaimRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return hme.claim(owner(principal), request);
    }

    @PostMapping("/pool/admit")
    public AddedToPool addToPool(Principal principal, @Valid @RequestBody AddToPoolRequest request) {
        return new AddedToPool(hme.addToPool(owner(principal), request));
    }

    @PutMapping("/connection")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void connect(Principal principal, @Valid @RequestBody ConnectRequest request) {
        hme.connect(owner(principal), request);
    }

    @PostMapping("/jobs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void generate(Principal principal, @Valid @RequestBody GenerateRequest request) {
        hme.generate(owner(principal), request);
    }

    @PostMapping("/jobs/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void retry(Principal principal) {
        hme.retry(owner(principal));
    }

    private int owner(Principal principal) {
        return auth.requireAccountId(principal.getName());
    }
}
