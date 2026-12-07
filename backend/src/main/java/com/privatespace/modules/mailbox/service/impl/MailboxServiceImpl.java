package com.privatespace.modules.mailbox.service.impl;

import com.privatespace.common.exception.ApiException;
import com.privatespace.modules.mailbox.dto.MailboxDtos.AccountResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.CreateRequest;
import com.privatespace.modules.mailbox.dto.MailboxDtos.DetailResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.FolderResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.HistoryResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.MessageResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.NewArrival;
import com.privatespace.modules.mailbox.dto.MailboxDtos.StatusResponse;
import com.privatespace.modules.mailbox.dto.MailboxDtos.UpdateRequest;
import com.privatespace.modules.mailbox.entity.MailFolder;
import com.privatespace.modules.mailbox.entity.MailProvider;
import com.privatespace.modules.mailbox.entity.MailboxAccountEntity;
import com.privatespace.modules.mailbox.entity.MailboxMessageSummary;
import com.privatespace.modules.mailbox.mapper.MailboxMapper;
import com.privatespace.modules.mailbox.service.MailboxService;
import com.privatespace.modules.mailbox.service.MailboxHmeService;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.MessagingException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class MailboxServiceImpl implements MailboxService {
    private final MailboxMapper mapper;
    private final MailImapGateway imap;
    private final MailCredentialCipher cipher;
    private final MailboxPoller poller;
    private final MailboxHmeService hme;
    private final TransactionTemplate transactions;

    MailboxServiceImpl(MailboxMapper mapper, MailImapGateway imap, MailCredentialCipher cipher, MailboxPoller poller, MailboxHmeService hme,
                       PlatformTransactionManager manager) {
        this.mapper = mapper;
        this.imap = imap;
        this.cipher = cipher;
        this.poller = poller;
        this.hme = hme;
        transactions = new TransactionTemplate(manager);
    }

    @Override
    @Transactional(readOnly = true)
    public StatusResponse status(int owner, String accountId, String recipient) {
        String filter = filter(recipient);
        var monitor = mapper.monitor(owner);
        var accounts = mapper.accounts(owner);
        var selected = accounts.stream().filter(account -> account.id().equals(accountId)).findFirst().orElse(null);
        boolean selectedOnly = monitor != null && monitor.selectedOnly();
        List<String> selectedIds = selectedOnly ? accounts.stream().filter(MailboxAccountEntity::monitorSelected)
                .map(MailboxAccountEntity::id).toList() : List.of();
        String focusedAccountId = selectedIds.size() == 1 ? selectedIds.get(0) : null;
        var latest = message(mapper.latestCode(owner, accountId, filter, false), filter);
        var unfiltered = filter == null && !selectedOnly && accountId == null ? latest
                : message(mapper.latestCode(owner, null, null, selectedOnly), null);
        boolean listening = monitor != null && monitor.listening();
        var latestMessage = mapper.history(owner, accountId, filter, null, 1, 0).stream().findFirst().orElse(null);
        List<NewArrival> arrivals = listening ? mapper.newArrivals(owner) : List.of();
        var latestArrival = arrivals.isEmpty() ? null : mapper.summary(owner, Long.parseLong(arrivals.get(0).messageId()));
        return new StatusResponse(listening, focusedAccountId, cipher.ready(),
                accounts.stream().map(MailboxServiceImpl::response).toList(), latest, unfiltered, folders(selected),
                arrivals, message(latestMessage, filter), message(latestArrival, null), selectedOnly, selectedIds, hme.directoryAvailable(owner));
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
        boolean includeHistory = !Boolean.FALSE.equals(request.includeHistory());
        MailImapGateway.Cursor baseline;
        try (var mailbox = imap.open(provider, email, credential)) {
            baseline = mailbox.initialPosition(includeHistory);
        }
        boolean syncAllFolders = request.syncAllFolders() != null ? request.syncAllFolders() : !Boolean.FALSE.equals(request.watchSpam());
        boolean watchSpam = syncAllFolders || !Boolean.FALSE.equals(request.watchSpam());
        SpamProbe spam = watchSpam ? probeSpam(provider, email, credential, includeHistory) : SpamProbe.EMPTY;
        var account = new MailboxAccountEntity(id, owner, provider.id(), email, aliases,
                cipher.encrypt(owner, id, provider.id(), email, credential), true, 1, baseline.uidValidity(),
                baseline.lastUid(), null, null, watchSpam, spam.path(), spam.validity(), spam.uid(), spam.error(),
                syncAllFolders, includeHistory, null, null, null, null, false, false, null);
        try {
            transactions.executeWithoutResult(status -> {
                mapper.ensureMonitor(owner, true);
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
        boolean syncAllFolders = request.syncAllFolders() == null ? account.syncAllFolders() : request.syncAllFolders();
        boolean watchSpam = syncAllFolders || (request.watchSpam() == null ? account.watchSpam() : request.watchSpam());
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
            spam = probeSpam(provider, account.email(), credential, false);
        }
        if (mapper.updateAccount(owner, id, account.revision(), aliases, encrypted, testing, watchSpam,
                spam.path(), spam.validity(), spam.uid(), spam.error(), syncAllFolders) == 0) {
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
                SpamProbe spam = probeSpam(provider, account.email(), credential, false);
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
        boolean changed = Boolean.TRUE.equals(transactions.execute(status -> {
            var account = mapper.lockAccount(owner, id);
            if (account == null) throw accountMissing();
            if (enabled) requireBackfillStopped(account);
            return mapper.setEnabled(owner, id, enabled) > 0;
        }));
        if (changed) poller.invalidate(id);
        if (enabled) poller.request(owner, false);
        return response(owned(owner, id));
    }

    @Override
    public void markArrivalSeen(int owner, String id, long messageId) {
        owned(owner, id);
        mapper.markArrivalSeen(owner, id, messageId);
    }

    @Override
    public void remove(int owner, String id, boolean deleteHistory) {
        removeAccounts(owner, List.of(id), deleteHistory);
    }

    @Override
    public void removeAccounts(int owner, List<String> ids, boolean deleteHistory) {
        List<String> selected = ids.stream().distinct().sorted().toList();
        transactions.executeWithoutResult(status -> {
            var monitor = mapper.lockMonitor(owner);
            if (mapper.removeAccounts(owner, selected) != selected.size()) throw accountMissing();
            if (deleteHistory) mapper.clearLocalMessages(owner, selected);
            if (monitor != null && monitor.selectedOnly()) stopWhenSelectionEmpty(owner);
        });
        selected.forEach(poller::invalidate);
    }

    @Override
    public void clearLocalMessages(int owner, String id) {
        transactions.executeWithoutResult(status -> {
            if (mapper.lockAccount(owner, id) == null) throw accountMissing();
            mapper.markLocalCleared(owner, id);
            mapper.clearBackfillPlan(id);
            mapper.clearLocalMessages(owner, List.of(id));
        });
        poller.invalidate(id);
    }

    @Override
    public int deleteMessages(int owner, List<String> ids) {
        List<Long> selected;
        try {
            selected = ids.stream().map(Long::valueOf).distinct().sorted().toList();
        } catch (NumberFormatException invalid) {
            throw new ApiException(400, "MAIL_INVALID_MESSAGE_ID", "邮件编号无效，请刷新后重试。");
        }
        return mapper.deleteMessages(owner, selected);
    }

    @Override
    public void backfill(int owner, String id, boolean latest) {
        if (!cipher.ready()) throw MailCredentialCipher.unavailable();
        boolean started = Boolean.TRUE.equals(transactions.execute(status -> {
            var account = mapper.lockAccount(owner, id);
            if (account == null) throw accountMissing();
            if (account.backfilling()) {
                if (account.backfillLatest() != latest) requireBackfillStopped(account);
                return false;
            }
            mapper.startBackfill(owner, id, latest);
            mapper.clearBackfillPlan(id);
            return true;
        }));
        if (started) poller.invalidate(id);
        poller.requestBackfill(owned(owner, id));
    }

    @Override
    public void setListening(int owner, boolean listening, String accountId, boolean resumeScope) {
        transactions.executeWithoutResult(status -> {
            mapper.ensureMonitor(owner, false);
            var monitor = mapper.lockMonitor(owner);
            if (listening && accountId != null) {
                var account = mapper.lockAccount(owner, accountId);
                if (account == null) throw accountMissing();
                requireBackfillStopped(account);
                selectFirstAccount(owner, accountId);
            } else {
                boolean selectedOnly = monitor.selectedOnly() && (!listening || resumeScope);
                if (monitor.selectedOnly() && !selectedOnly) mapper.clearMonitorSelection(owner, null);
                mapper.setMonitor(owner, listening, selectedOnly);
            }
        });
        if (listening) poller.request(owner, false);
        else mapper.accounts(owner).forEach(account -> poller.invalidate(account.id()));
    }

    @Override
    public void setAccountListening(int owner, String id, boolean listening) {
        boolean changed = Boolean.TRUE.equals(transactions.execute(status -> {
            mapper.ensureMonitor(owner, false);
            var monitor = mapper.lockMonitor(owner);
            var account = mapper.lockAccount(owner, id);
            if (account == null) throw accountMissing();
            if (listening) {
                requireBackfillStopped(account);
                if (!monitor.listening()) {
                    selectFirstAccount(owner, id);
                    return true;
                }
                return (monitor.selectedOnly() ? mapper.setMonitorSelected(owner, id, true, true)
                        : mapper.setEnabled(owner, id, true)) > 0;
            }
            if (!monitor.selectedOnly()) return mapper.setEnabled(owner, id, false) > 0;
            boolean removed = mapper.setMonitorSelected(owner, id, false, account.enabled()) > 0;
            if (removed) stopWhenSelectionEmpty(owner);
            return removed;
        }));
        if (listening) poller.request(owner, false);
        else if (changed) poller.invalidate(id);
    }

    private void selectFirstAccount(int owner, String id) {
        mapper.clearMonitorSelection(owner, id);
        mapper.setMonitorSelected(owner, id, true, true);
        mapper.setMonitor(owner, true, true);
    }

    private void stopWhenSelectionEmpty(int owner) {
        if (!mapper.hasMonitorSelection(owner)) mapper.setMonitor(owner, false, false);
    }

    @Override
    public void refresh(int owner, String accountId) {
        if (!cipher.ready()) throw MailCredentialCipher.unavailable();
        if (accountId != null) {
            var account = owned(owner, accountId);
            requireBackfillStopped(account);
            var monitor = mapper.monitor(owner);
            if (!account.enabled() || monitor == null || !monitor.includes(account)) {
                throw new ApiException(409, "MAIL_REFRESH_OUT_OF_SCOPE", "该邮箱当前不在收取范围内，可在邮箱账号列表启用监听。");
            }
        }
        poller.request(owner, true, accountId);
    }

    @Override
    @Transactional(readOnly = true)
    public HistoryResponse history(int owner, String accountId, String recipient, String folder, int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 50) {
            throw new ApiException(400, "MAIL_PAGE_INVALID", "分页参数无效。");
        }
        String filter = filter(recipient);
        if (folder != null && (folder.isEmpty() || folder.length() > 700)) {
            throw new ApiException(400, "MAIL_FOLDER_INVALID", "文件夹名称无效。");
        }
        long total = mapper.countHistory(owner, accountId, filter, folder);
        long offset = ((long) page - 1) * pageSize;
        return new HistoryResponse(page, pageSize, total,
                mapper.history(owner, accountId, filter, folder, pageSize, offset).stream().map(item -> message(item, filter)).toList());
    }

    @Override
    public DetailResponse detail(int owner, long id, boolean includeSource) {
        var entity = mapper.detail(owner, id, includeSource);
        if (entity == null) throw new ApiException(404, "MAIL_NOT_FOUND", "邮件不存在。");
        var message = message(new MailboxMessageSummary(entity.id(), entity.receivedAt(), entity.sender(),
                entity.subject(), entity.recipient(), entity.recipients(), entity.code(), entity.sourceFolder(),
                entity.remoteFolder(), entity.hiddenRecipient()), null);
        byte[] savedMime = entity.rawMessage();
        String raw = savedMime == null ? null : new String(savedMime, StandardCharsets.UTF_8);
        String bodyHtml = null;
        if (savedMime != null && "available".equals(entity.detailStatus())) {
            try {
                bodyHtml = MailBodyPreview.html(savedMime);
            } catch (MessagingException | IOException | RuntimeException unreadable) {
                // Retain the stored plain-text body and MIME source if the preview cannot be reconstructed.
            }
        }
        return new DetailResponse(message, entity.body(), bodyHtml, raw, entity.detailStatus(), entity.verificationLinks().lines().toList());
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

    private SpamProbe probeSpam(MailProvider provider, String email, String credential, boolean includeHistory) {
        try (var folder = imap.open(provider, email, credential, MailFolder.SPAM)) {
            var cursor = folder.initialPosition(includeHistory);
            return new SpamProbe(folder.folderName(), cursor.uidValidity(), cursor.lastUid(), null);
        } catch (ApiException error) {
            // A zero UID without a folder preserves the backfill choice until the folder is accessible.
            return new SpamProbe(null, null, includeHistory ? 0L : null, error.code());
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
                account.watchSpam() && account.spamFolder() != null && account.spamError() == null, account.spamError(),
                account.syncAllFolders(), account.folderDiscoveryError(), account.backfillState(), account.backfillError(), account.backfillLatest());
    }

    private static void requireBackfillStopped(MailboxAccountEntity account) {
        if (account.backfilling()) throw new ApiException(409, "MAIL_BACKFILL_RUNNING", "该账号正在补收历史邮件，完成后可恢复监听。");
    }

    private List<FolderResponse> folders(MailboxAccountEntity account) {
        if (account == null) return List.of();
        var entries = new LinkedHashMap<String, FolderResponse>();
        entries.put("INBOX", new FolderResponse("INBOX", MailFolder.INBOX.id(), account.connectionError()));
        if (account.spamFolder() != null) {
            entries.put(account.spamFolder(), new FolderResponse(account.spamFolder(), MailFolder.SPAM.id(), account.spamError()));
        }
        mapper.folderCursors(account.id()).forEach(folder -> entries.putIfAbsent(folder.remoteFolder(),
                new FolderResponse(folder.remoteFolder(), MailFolder.OTHER.id(), folder.errorCode())));
        return List.copyOf(entries.values());
    }

    private static MessageResponse message(MailboxMessageSummary summary, String filter) {
        if (summary == null) return null;
        return new MessageResponse(Long.toString(summary.id()), instant(summary.receivedAt()), summary.sender(), summary.subject(),
                filter != null ? filter : summary.recipient(), summary.recipients().lines().toList(), summary.code(),
                summary.sourceFolder(), summary.remoteFolder(), summary.hiddenRecipient());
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
