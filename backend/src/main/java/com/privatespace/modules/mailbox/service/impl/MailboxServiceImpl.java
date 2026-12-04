package com.privatespace.modules.mailbox.service.impl;

import com.privatespace.common.exception.ApiException;
import com.privatespace.modules.mailbox.dto.MailboxDtos.AccountResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.CreateRequest;
import com.privatespace.modules.mailbox.dto.MailboxDtos.DetailResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.HistoryResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.MessageResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.StatusResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.UpdateRequest;
import com.privatespace.modules.mailbox.entity.MailFolder;
import com.privatespace.modules.mailbox.entity.MailProvider;
import com.privatespace.modules.mailbox.entity.MailboxAccountEntity;
import com.privatespace.modules.mailbox.entity.MailboxMessageSummary;
import com.privatespace.modules.mailbox.mapper.MailboxMapper;
import com.privatespace.modules.mailbox.service.MailboxService;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class MailboxServiceImpl implements MailboxService {
    private final MailboxMapper mapper;
    private final MailImapGateway imap;
    private final MailCredentialCipher cipher;
    private final MailboxPoller poller;
    private final TransactionTemplate transactions;

    MailboxServiceImpl(MailboxMapper mapper, MailImapGateway imap, MailCredentialCipher cipher, MailboxPoller poller,
                       PlatformTransactionManager manager) {
        this.mapper = mapper;
        this.imap = imap;
        this.cipher = cipher;
        this.poller = poller;
        transactions = new TransactionTemplate(manager);
    }

    @Override
    public StatusResponse status(int owner, String recipient) {
        String filter = filter(recipient);
        var monitor = mapper.monitor(owner);
        var accounts = mapper.accounts(owner).stream().map(MailboxServiceImpl::response).toList();
        var latest = message(mapper.latestCode(owner, filter), filter);
        var unfiltered = filter == null ? latest : message(mapper.latestCode(owner, null), null);
        return new StatusResponse(monitor != null && monitor.listening(), cipher.ready(), accounts, latest, unfiltered);
    }

    @Override
    public AccountResponse add(int owner, CreateRequest request) {
        if (!cipher.ready()) throw MailCredentialCipher.unavailable();
        MailProvider provider = MailProvider.fromId(request.provider());
        String email = address(request.email());
        String aliases = aliases(request.aliases(), email);
        String credential = secret(provider, request.credential());
        if (mapper.accounts(owner).stream().anyMatch(a -> a.provider().equals(provider.id()) && a.email().equals(email))) {
            throw duplicate();
        }
        String id = UUID.randomUUID().toString();
        MailImapGateway.Cursor baseline;
        try (var mailbox = imap.open(provider, email, credential)) {
            baseline = mailbox.currentEnd();
        }
        boolean watchSpam = !Boolean.FALSE.equals(request.watchSpam());
        SpamProbe spam = watchSpam ? probeSpam(provider, email, credential) : SpamProbe.EMPTY;
        var account = new MailboxAccountEntity(id, owner, provider.id(), email, aliases,
                cipher.encrypt(owner, id, provider.id(), email, credential), true, 1, baseline.uidValidity(),
                baseline.lastUid(), null, null, watchSpam, spam.path(), spam.validity(), spam.uid(), spam.error());
        try {
            transactions.executeWithoutResult(status -> {
                mapper.ensureMonitor(owner);
                mapper.insertAccount(account);
            });
        } catch (DuplicateKeyException ignored) {
            throw duplicate();
        }
        poller.request(owner, false);
        return response(owned(owner, id));
    }

    @Override
    public AccountResponse edit(int owner, String id, UpdateRequest request) {
        var account = owned(owner, id);
        String aliases = aliases(request.aliases(), account.email());
        byte[] encrypted = account.credential();
        MailProvider provider = MailProvider.fromId(account.provider());
        boolean watchSpam = request.watchSpam() == null ? account.watchSpam() : request.watchSpam();
        boolean testing = request.credential() != null && !request.credential().isBlank();
        String changed = null;
        if (testing) {
            if (!cipher.ready()) throw MailCredentialCipher.unavailable();
            changed = secret(provider, request.credential());
            validate(provider, account.email(), changed);
            encrypted = cipher.encrypt(owner, id, account.provider(), account.email(), changed);
        }
        SpamProbe spam = SpamProbe.EMPTY;
        if (watchSpam && !account.watchSpam()) {
            String credential = changed != null ? changed : cipher.decrypt(owner, id, account.provider(), account.email(), encrypted);
            spam = probeSpam(provider, account.email(), credential);
        }
        if (mapper.updateAccount(owner, id, account.revision(), aliases, encrypted, testing, watchSpam,
                spam.path(), spam.validity(), spam.uid(), spam.error()) == 0) {
            throw new ApiException(409, "MAIL_ACCOUNT_CHANGED", "该账号已被其他操作更新，请刷新后重试。");
        }
        poller.invalidate(id);
        return response(owned(owner, id));
    }

    @Override
    public AccountResponse test(int owner, String id) {
        var account = owned(owner, id);
        try {
            String credential = cipher.decrypt(owner, id, account.provider(), account.email(), account.credential());
            MailProvider provider = MailProvider.fromId(account.provider());
            validate(provider, account.email(), credential);
            mapper.markConnection(owner, id, account.revision(), null);
            if (account.watchSpam()) {
                SpamProbe spam = probeSpam(provider, account.email(), credential);
                mapper.markSpamConnection(owner, id, account.revision(), spam.error());
                if (spam.error() == null) poller.invalidate(id);
            }
        } catch (ApiException failure) {
            mapper.markConnection(owner, id, account.revision(), failure.code());
            throw failure;
        }
        return response(owned(owner, id));
    }

    @Override
    public AccountResponse setEnabled(int owner, String id, boolean enabled) {
        owned(owner, id);
        if (mapper.setEnabled(owner, id, enabled) > 0) poller.invalidate(id);
        if (enabled) poller.request(owner, false);
        return response(owned(owner, id));
    }

    @Override
    public void remove(int owner, String id) {
        if (mapper.removeAccount(owner, id) == 0) throw accountMissing();
        poller.invalidate(id);
    }

    @Override
    public void setListening(int owner, boolean listening) {
        mapper.setMonitor(owner, listening);
        if (listening) poller.request(owner, false);
        else mapper.accounts(owner).forEach(account -> poller.invalidate(account.id()));
    }

    @Override
    public void refresh(int owner) {
        if (!cipher.ready()) throw MailCredentialCipher.unavailable();
        poller.request(owner, true);
    }

    @Override
    @Transactional(readOnly = true)
    public HistoryResponse history(int owner, String recipient, int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 50) {
            throw new ApiException(400, "MAIL_PAGE_INVALID", "分页参数无效。");
        }
        String filter = filter(recipient);
        long total = mapper.countHistory(owner, filter);
        long offset = ((long) page - 1) * pageSize;
        return new HistoryResponse(page, pageSize, total,
                mapper.history(owner, filter, pageSize, offset).stream().map(item -> message(item, filter)).toList());
    }

    @Override
    public DetailResponse detail(int owner, long id) {
        var entity = mapper.detail(owner, id);
        if (entity == null) throw new ApiException(404, "MAIL_NOT_FOUND", "邮件不存在。");
        var message = message(new MailboxMessageSummary(entity.id(), entity.receivedAt(), entity.sender(),
                entity.subject(), entity.recipient(), entity.recipients(), entity.code(), entity.sourceFolder()), null);
        String raw = entity.rawMessage() == null ? null : new String(entity.rawMessage(), StandardCharsets.UTF_8);
        return new DetailResponse(message, entity.body(), raw, entity.detailStatus(), entity.verificationLinks().lines().toList());
    }

    private MailboxAccountEntity owned(int owner, String id) {
        var account = mapper.account(owner, id);
        if (account == null) throw accountMissing();
        return account;
    }

    private void validate(MailProvider provider, String email, String credential) {
        try (var mailbox = imap.open(provider, email, credential)) {
            mailbox.currentEnd();
        }
    }

    private SpamProbe probeSpam(MailProvider provider, String email, String credential) {
        try (var folder = imap.open(provider, email, credential, MailFolder.SPAM)) {
            var cursor = folder.currentEnd();
            return new SpamProbe(folder.folderName(), cursor.uidValidity(), cursor.lastUid(), null);
        } catch (ApiException error) {
            return new SpamProbe(null, null, null, error.code());
        }
    }

    private record SpamProbe(String path, Long validity, Long uid, String error) {
        private static final SpamProbe EMPTY = new SpamProbe(null, null, null, null);
    }

    private static String secret(MailProvider provider, String provided) {
        String credential = provided.strip();
        if (provider == MailProvider.GMAIL) credential = credential.replace(" ", "");
        if (credential.isEmpty() || credential.codePoints().anyMatch(Character::isISOControl)
                || credential.getBytes(StandardCharsets.UTF_8).length > 1024) {
            throw new ApiException(400, "MAIL_CREDENTIAL_INVALID", "请输入服务商提供的专用凭据。");
        }
        return credential;
    }

    private static String aliases(List<String> supplied, String primary) {
        if (supplied == null) return "";
        return String.join("\n", supplied.stream().map(MailboxServiceImpl::address)
                .filter(alias -> !primary.equals(alias)).distinct().toList());
    }

    private static String filter(String value) {
        return value == null || value.isBlank() ? null : address(value);
    }

    private static String address(String value) {
        String clean = value.strip().toLowerCase(Locale.ROOT);
        try {
            if (clean.length() > 254 || clean.codePoints().anyMatch(Character::isISOControl)) {
                throw new AddressException();
            }
            InternetAddress parsed = new InternetAddress(clean, true);
            parsed.validate();
            if (clean.equals(parsed.getAddress()) && !parsed.isGroup() && clean.contains("@")) return clean;
        } catch (AddressException ignored) {
            // Only a single mailbox address may be used for each configured address or filter.
        }
        throw new ApiException(400, "MAIL_ADDRESS_INVALID", "请输入完整的邮箱地址。");
    }

    private static AccountResponse response(MailboxAccountEntity account) {
        return new AccountResponse(account.id(), account.provider(), account.email(), account.aliases().lines().toList(),
                account.enabled(), instant(account.lastCheckedAt()), account.connectionError(), account.watchSpam(),
                account.spamFolder() != null && account.spamError() == null, account.spamError());
    }

    private static MessageResponse message(MailboxMessageSummary summary, String filter) {
        if (summary == null) return null;
        return new MessageResponse(Long.toString(summary.id()), instant(summary.receivedAt()), summary.sender(), summary.subject(),
                filter != null ? filter : summary.recipient(), summary.recipients().lines().toList(), summary.code(), summary.sourceFolder());
    }

    private static Instant instant(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static ApiException duplicate() {
        return new ApiException(409, "MAIL_ACCOUNT_DUPLICATE", "该邮箱账号已添加。");
    }

    private static ApiException accountMissing() {
        return new ApiException(404, "MAIL_ACCOUNT_NOT_FOUND", "邮箱账号不存在。");
    }
}
