package com.privatespace.modules.mailbox.controller;

import com.privatespace.modules.auth.service.AuthService;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.AddedToPool;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Alias;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.AppleAddressPage;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.ClaimRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.ConnectRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.ExportAddressesRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.GenerateRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.MarkedUsed;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.PoolAddressesRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.RemovedFromPool;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Status;
import com.privatespace.modules.mailbox.service.MailboxHmeService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.List;
import java.util.UUID;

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
                         @RequestParam(defaultValue = "all") String filter, @RequestParam(defaultValue = "") String q,
                         @RequestParam(required = false) String poolAccountId,
                         @RequestParam(required = false) String connectionId, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return hme.status(owner(principal), page, filter, q, connectionId, poolAccountId);
    }

    @GetMapping("/apple-addresses")
    public AppleAddressPage appleAddresses(Principal principal, @RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "all") String filter,
                                            @RequestParam(defaultValue = "false") boolean poolUsedOnly,
                                            @RequestParam(defaultValue = "") String q,
                                            @RequestParam(required = false) String connectionId, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return hme.appleAddresses(owner(principal), page, filter, poolUsedOnly, q, connectionId);
    }

    @PostMapping("/apple-addresses/sync")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void syncAppleAddresses(Principal principal, @RequestParam(required = false) String connectionId) {
        hme.syncAppleAddresses(owner(principal), connectionId);
    }

    @PostMapping("/apple-addresses/{id}/deactivate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deactivateAppleAddress(Principal principal, @PathVariable String id,
                                       @RequestParam(required = false) String connectionId) {
        hme.changeAppleAddress(owner(principal), id, false, connectionId, false);
    }

    @PostMapping("/apple-addresses/{id}/delete")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteAppleAddress(Principal principal, @PathVariable String id,
                                   @RequestParam(required = false) String connectionId,
                                   @RequestParam(defaultValue = "false") boolean removeFromPool) {
        hme.changeAppleAddress(owner(principal), id, true, connectionId, removeFromPool);
    }

    @PostMapping("/pool/remove")
    public RemovedFromPool removeFromPool(Principal principal, @Valid @RequestBody PoolAddressesRequest request) {
        return new RemovedFromPool(hme.removeFromPool(owner(principal), request));
    }

    @PostMapping("/pool/claim")
    public Alias claim(Principal principal, @Valid @RequestBody ClaimRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return hme.claim(owner(principal), request);
    }

    @PostMapping("/pool/admit")
    public AddedToPool addToPool(Principal principal, @Valid @RequestBody PoolAddressesRequest request) {
        return new AddedToPool(hme.addToPool(owner(principal), request));
    }

    @PostMapping("/pool/mark-used")
    public MarkedUsed markUsed(Principal principal, @Valid @RequestBody PoolAddressesRequest request) {
        return new MarkedUsed(hme.markUsed(owner(principal), request));
    }

    @GetMapping("/pool/export")
    public ResponseEntity<String> exportAll(Principal principal, @RequestParam(required = false) String poolAccountId) {
        return addressFile(hme.exportAvailable(owner(principal), null, poolAccountId));
    }

    @PostMapping("/pool/export")
    public ResponseEntity<String> exportSelected(Principal principal, @Valid @RequestBody PoolAddressesRequest request) {
        return addressFile(hme.exportAvailable(owner(principal), request.addresses(), request.poolAccountId()));
    }

    @PostMapping("/pool/export-and-mark")
    public ResponseEntity<String> exportAndMark(Principal principal, @Valid @RequestBody ExportAddressesRequest request) {
        return addressFile(hme.exportAndMarkUsed(owner(principal), request));
    }

    @PostMapping("/pool/available/mark-used")
    public MarkedUsed markAvailableUsed(Principal principal, @Valid @RequestBody PoolAddressesRequest request) {
        return new MarkedUsed(hme.markAvailableUsed(owner(principal), request));
    }

    @PutMapping("/connection")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void connect(Principal principal, @Valid @RequestBody ConnectRequest request, HttpServletResponse response) {
        response.setHeader("X-HME-Connection-Id", hme.connect(owner(principal), request));
        response.setHeader("Cache-Control", "no-store");
    }

    @PostMapping("/jobs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void generate(Principal principal, @Valid @RequestBody GenerateRequest request,
                         @RequestParam(required = false) String connectionId) {
        hme.generate(owner(principal), request, connectionId);
    }

    @PostMapping("/jobs/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void retry(Principal principal, @RequestParam(required = false) String connectionId) {
        hme.retry(owner(principal), connectionId);
    }

    @PostMapping("/jobs/{id}/cancel-retry")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancelRetry(Principal principal, @PathVariable UUID id) {
        hme.cancelRetry(owner(principal), id);
    }

    private static ResponseEntity<String> addressFile(List<String> addresses) {
        return addressFile(addresses.isEmpty() ? "" : String.join("\n", addresses) + "\n");
    }

    private static ResponseEntity<String> addressFile(String contents) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("icloud-available-addresses.txt").build().toString())
                .body(contents);
    }

    private int owner(Principal principal) {
        return auth.requireAccountId(principal.getName());
    }
}
