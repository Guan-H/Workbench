package com.privatespace.modules.mailbox.service.impl;

import com.privatespace.common.exception.ApiException;
import com.privatespace.modules.mailbox.entity.MailFolder;
import com.privatespace.modules.mailbox.entity.MailProvider;
import com.privatespace.modules.mailbox.entity.MailboxAccountEntity;
import com.privatespace.modules.mailbox.entity.MailboxBackfillFolder;
import com.privatespace.modules.mailbox.entity.MailboxFolderCursor;
import com.privatespace.modules.mailbox.entity.MailboxMonitorEntity;
import com.privatespace.modules.mailbox.mapper.MailboxHmeMapper;
import com.privatespace.modules.mailbox.mapper.MailboxMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Inbox and junk are checked independently. Other folders share a rotating check per account. */
@Component
final class MailboxPoller {
    private static final Logger LOG = LoggerFactory.getLogger(MailboxPoller.class);
    private static final int BACKFILL_BATCHES_PER_CHECK = 8;
    private final MailboxMapper mapper;
    private final MailboxHmeMapper hme;
    private final MailImapGateway imap;
    private final MailCredentialCipher cipher;
    private final TransactionTemplate transactions;
    private final Map<JobKey, Job> jobs = new ConcurrentHashMap<>();
    private final Set<String> backfillWorkers = ConcurrentHashMap.newKeySet();
    private final ExecutorService workers = Executors.newFixedThreadPool(4, task -> {
        Thread thread = new Thread(task, "mailbox-imap");
        thread.setDaemon(true);
        return thread;
    });

    MailboxPoller(MailboxMapper mapper, MailboxHmeMapper hme, MailImapGateway imap, MailCredentialCipher cipher,
                  PlatformTransactionManager manager) {
        this.mapper = mapper;
        this.hme = hme;
        this.imap = imap;
        this.cipher = cipher;
        transactions = new TransactionTemplate(manager);
    }

    @Scheduled(fixedRate = 3000, initialDelay = 1500)
    void schedule() {
        if (!cipher.ready()) return;
        mapper.backfillingAccounts().forEach(this::requestBackfill);
        Map<Integer, MailboxMonitorEntity> monitors = new HashMap<>();
        mapper.activeMonitors().forEach(monitor -> monitors.put(monitor.ownerId(), monitor));
        Set<JobKey> active = new HashSet<>();
        for (MailboxAccountEntity account : mapper.enabledAccounts()) {
            MailboxMonitorEntity monitor = monitors.get(account.ownerId());
            if (monitor != null && monitor.includes(account)) {
                for (JobKey key : keys(account)) {
                    active.add(key);
                    dispatch(key, account, monitor, false);
                }
            }
        }
        jobs.forEach((id, job) -> {
            if (!active.contains(id) && !job.manualWhileStopped) retire(id, job);
        });
    }

    void request(int owner, boolean manual) {
        request(owner, manual, null);
    }

    void request(int owner, boolean manual, String accountId) {
        if (!cipher.ready()) return;
        MailboxMonitorEntity monitor = mapper.monitor(owner);
        if (monitor == null || (!manual && !monitor.listening())) return;
        for (MailboxAccountEntity account : mapper.accounts(owner)) {
            if (accountId != null && !accountId.equals(account.id())) continue;
            if (!account.enabled() || !monitor.includes(account)) continue;
            for (JobKey key : keys(account)) dispatch(key, account, monitor, manual);
        }
    }

    void invalidate(String id) {
        for (MailFolder source : MailFolder.values()) {
            JobKey key = new JobKey(id, source);
            Job job = jobs.get(key);
            if (job != null) retire(key, job);
        }
    }

    void requestBackfill(MailboxAccountEntity account) {
        if (!cipher.ready() || !account.backfilling() || !backfillWorkers.add(account.id())) return;
        try {
            workers.execute(() -> {
                try {
                    checkBackfill(account);
                } catch (ApiException failure) {
                    finishBackfill(account, failure.code());
                } catch (RuntimeException failure) {
                    LOG.warn("Could not persist mailbox history backfill: {}", failure.getClass().getSimpleName());
                } finally {
                    backfillWorkers.remove(account.id());
                }
            });
        } catch (RejectedExecutionException shuttingDown) {
            backfillWorkers.remove(account.id());
        }
    }

    private void checkBackfill(MailboxAccountEntity snapshot) {
        var account = mapper.account(snapshot.ownerId(), snapshot.id());
        if (!currentBackfill(snapshot, account)) return;
        if (account.backfillLatest()) {
            backfillLatest(account);
            return;
        }
        if (mapper.hasBackfillPlan(account.id()) && mapper.nextBackfillFolder(account.id()) == null) {
            finishBackfill(account, null);
            return;
        }
        var provider = MailProvider.fromId(account.provider());
        String credential = cipher.decrypt(account.ownerId(), account.id(), account.provider(), account.email(), account.credential());
        try (var session = imap.connect(provider, account.email(), credential)) {
            if (!mapper.hasBackfillPlan(account.id())) planBackfill(session, provider, account);
            for (int step = 0; step < BACKFILL_BATCHES_PER_CHECK; step++) {
                var next = mapper.nextBackfillFolder(account.id());
                if (next == null || !currentBackfill(account, mapper.account(account.ownerId(), account.id()))) break;
                syncBackfillBatch(session, account, next);
            }
        }
        if (mapper.nextBackfillFolder(account.id()) == null) finishBackfill(account, null);
    }

    private void backfillLatest(MailboxAccountEntity account) {
        var provider = MailProvider.fromId(account.provider());
        String credential = cipher.decrypt(account.ownerId(), account.id(), account.provider(), account.email(), account.credential());
        MailImapGateway.LatestMessage latest;
        try (var session = imap.connect(provider, account.email(), credential)) {
            latest = session.latest(provider);
        }
        transactions.executeWithoutResult(status -> {
            var current = mapper.lockAccount(account.ownerId(), account.id());
            if (!currentBackfill(account, current)) return;
            if (latest != null) {
                var position = new FolderPosition(latest.folder().path(), latest.uidValidity(), latest.incoming().uid());
                insert(current, latest.folder().source(), position, latest.incoming(), false);
            }
            mapper.finishBackfill(current.ownerId(), current.id(), "complete", null);
        });
    }

    private void planBackfill(MailImapGateway.FolderSession session, MailProvider provider, MailboxAccountEntity account) {
        List<MailboxBackfillFolder> plan = new ArrayList<>();
        for (var folder : session.historyFolders(provider)) {
            try (var connection = session.open(folder.path(), false)) {
                var end = connection.currentEnd();
                plan.add(new MailboxBackfillFolder(folder.path(), folder.source(), end.uidValidity(), 0, end.lastUid()));
            }
        }
        transactions.executeWithoutResult(status -> {
            var current = mapper.lockAccount(account.ownerId(), account.id());
            if (!currentBackfill(account, current) || mapper.hasBackfillPlan(account.id())) return;
            for (var folder : plan) {
                mapper.insertBackfillFolder(account.id(), folder);
                if (folder.targetUid() == 0) saveBackfillPosition(current, folder);
            }
        });
    }

    private void syncBackfillBatch(MailImapGateway.FolderSession session, MailboxAccountEntity account, MailboxBackfillFolder folder) {
        MailImapGateway.ReadBatch batch;
        try (var connection = session.open(folder.path(), false)) {
            if (connection.uidValidity() != folder.uidValidity()) {
                throw new ApiException(409, "MAIL_BACKFILL_UID_CHANGED", "邮箱文件夹重新分配了邮件编号，请重新补收。");
            }
            batch = connection.readAfter(folder.lastUid(), folder.targetUid());
        }
        transactions.executeWithoutResult(status -> {
            var current = mapper.lockAccount(account.ownerId(), account.id());
            if (!currentBackfill(account, current) || !folder.equals(mapper.nextBackfillFolder(account.id()))) return;
            var position = new FolderPosition(folder.path(), folder.uidValidity(), batch.lastUid());
            for (var incoming : batch.messages()) insert(current, folder.source(), position, incoming, false);
            mapper.advanceBackfill(current.id(), folder.path(), batch.lastUid());
            if (batch.lastUid() == folder.targetUid()) saveBackfillPosition(current, folder);
        });
    }

    private void saveBackfillPosition(MailboxAccountEntity account, MailboxBackfillFolder folder) {
        switch (folder.source()) {
            case INBOX -> mapper.markRead(account.ownerId(), account.id(), account.revision(), folder.uidValidity(), folder.targetUid());
            case SPAM -> mapper.markSpamRead(account.ownerId(), account.id(), account.revision(), folder.path(),
                    folder.uidValidity(), folder.targetUid(), null);
            case OTHER -> mapper.markFolderRead(account.id(), folder.path(), folder.uidValidity(), folder.targetUid());
        }
    }

    private void finishBackfill(MailboxAccountEntity account, String error) {
        transactions.executeWithoutResult(status -> {
            var current = mapper.lockAccount(account.ownerId(), account.id());
            if (!currentBackfill(account, current)) return;
            if (error == null && (!mapper.hasBackfillPlan(account.id()) || mapper.nextBackfillFolder(account.id()) != null)) return;
            mapper.finishBackfill(account.ownerId(), account.id(), error == null ? "complete" : "failed", error);
            if (error == null) mapper.markFolderDiscovery(account.ownerId(), account.id(), null);
        });
    }

    private static boolean currentBackfill(MailboxAccountEntity expected, MailboxAccountEntity current) {
        return current != null && current.backfilling() && current.revision() == expected.revision();
    }

    private List<JobKey> keys(MailboxAccountEntity account) {
        JobKey inbox = new JobKey(account.id(), MailFolder.INBOX);
        if (account.syncAllFolders()) {
            return List.of(inbox, new JobKey(account.id(), MailFolder.SPAM), new JobKey(account.id(), MailFolder.OTHER));
        }
        return account.watchSpam() ? List.of(inbox, new JobKey(account.id(), MailFolder.SPAM)) : List.of(inbox);
    }

    private void dispatch(JobKey key, MailboxAccountEntity account, MailboxMonitorEntity monitor, boolean manual) {
        Job job = jobs.computeIfAbsent(key, ignored -> new Job());
        if (job.retired || (!manual && Instant.now().isBefore(job.retryAfter))
                || !job.running.compareAndSet(false, true)) return;
        job.manualWhileStopped = !monitor.listening();
        workers.execute(() -> {
            try {
                if (!job.retired) check(job, key.source(), account, monitor, manual);
            } catch (ApiException error) {
                job.disconnect();
                if (List.of("MAIL_AUTH_FAILED", "MAIL_TLS_FAILED").contains(error.code())) {
                    // Avoid repeated credential failures against a provider every three seconds.
                    job.retryAfter = Instant.now().plusSeconds(30);
                } else if ("MAIL_SPAM_UNAVAILABLE".equals(error.code()) || key.source() == MailFolder.OTHER) {
                    job.retryAfter = Instant.now().plusSeconds(60);
                }
                try {
                    if (key.source() == MailFolder.OTHER) recordDiscovery(account, monitor, error.code());
                    else recordOutcome(key.source(), account, monitor, null, List.of(), error.code());
                } catch (RuntimeException failure) {
                    LOG.warn("Could not record mailbox check result: {}", failure.getClass().getSimpleName());
                }
            } catch (RuntimeException error) {
                job.disconnect();
                LOG.warn("Mailbox check interrupted: {}", error.getClass().getSimpleName());
            } finally {
                if (!monitor.listening()) job.retired = true;
                job.running.set(false);
                if (job.retired) retire(key, job);
            }
        });
    }

    private void check(Job job, MailFolder source, MailboxAccountEntity scheduled, MailboxMonitorEntity monitor, boolean manual) {
        MailboxAccountEntity current = mapper.account(scheduled.ownerId(), scheduled.id());
        if (!available(current, source) || current.revision() != scheduled.revision()) return;
        MailboxMonitorEntity state = mapper.monitor(current.ownerId());
        if (state == null || state.generation() != monitor.generation() || !state.includes(current)) return;
        if (source == MailFolder.OTHER) {
            checkOtherFolders(job, current, state, manual);
            return;
        }
        if (job.connection == null || job.revision != current.revision() || job.generation != state.generation()) {
            job.disconnect();
            String secret = cipher.decrypt(current.ownerId(), current.id(), current.provider(), current.email(), current.credential());
            job.connection = imap.open(MailProvider.fromId(current.provider()), current.email(), secret, source);
            job.revision = current.revision();
            job.generation = state.generation();
        }
        String path = source == MailFolder.INBOX ? "INBOX" : job.connection.folderName();
        long validity = job.connection.uidValidity();
        FolderPosition previous = position(current, source);
        if (previous == null || !path.equals(previous.path()) || previous.validity() != validity) {
            boolean backfill = previous != null ? previous.uid() == 0
                    : source == MailFolder.SPAM && Long.valueOf(0).equals(current.spamLastUid());
            MailImapGateway.Cursor baseline = job.connection.initialPosition(backfill);
            recordOutcome(source, current, state, new FolderPosition(path, baseline.uidValidity(), baseline.lastUid()),
                    List.of(), previous == null ? null : "MAIL_UID_RESET");
            job.retryAfter = Instant.EPOCH;
            return;
        }
        MailImapGateway.ReadBatch batch = job.connection.readAfter(previous.uid());
        recordOutcome(source, current, state, new FolderPosition(path, validity, batch.lastUid()), batch.messages(), null);
        job.retryAfter = Instant.EPOCH;
    }

    private static boolean available(MailboxAccountEntity account, MailFolder source) {
        return account != null && account.enabled() && switch (source) {
            case INBOX -> true;
            case SPAM -> account.watchSpam();
            case OTHER -> account.syncAllFolders();
        };
    }

    private void checkOtherFolders(Job job, MailboxAccountEntity account, MailboxMonitorEntity monitor, boolean manual) {
        MailProvider provider = MailProvider.fromId(account.provider());
        if (job.folderSession == null || job.revision != account.revision() || job.generation != monitor.generation()) {
            job.disconnect();
            String credential = cipher.decrypt(account.ownerId(), account.id(), account.provider(), account.email(), account.credential());
            job.folderSession = imap.connect(provider, account.email(), credential);
            job.revision = account.revision();
            job.generation = monitor.generation();
        }
        if (manual || !Instant.now().isBefore(job.discoverAfter)) {
            var discovered = job.folderSession.otherPaths(provider, account.watchSpam());
            String warning = discovered.truncated() ? "MAIL_FOLDER_PATH_TOO_LONG" : null;
            if (!Objects.equals(account.folderDiscoveryError(), warning)) recordDiscovery(account, monitor, warning);
            job.folders = discovered.paths();
            job.discoverAfter = Instant.now().plusSeconds(60);
        }
        int count = job.folders.size();
        int checks = manual ? count : Math.min(count, 1);
        for (int i = 0; i < checks && !job.retired; i++) {
            int index = Math.floorMod(job.nextFolder, count);
            job.nextFolder = (index + 1) % count;
            checkOtherFolder(job.folderSession, account, monitor, job.folders.get(index));
        }
        job.retryAfter = Instant.EPOCH;
    }

    private void checkOtherFolder(MailImapGateway.FolderSession session, MailboxAccountEntity account,
                                  MailboxMonitorEntity monitor, String path) {
        MailboxFolderCursor before = mapper.folderCursor(account.id(), path);
        try (var connection = session.open(path, false)) {
            long validity = connection.uidValidity();
            long uid = before != null && Objects.equals(before.uidValidity(), validity) && before.lastUid() != null
                    ? before.lastUid() : connection.initialPosition(account.includeFolderHistory()).lastUid();
            var batch = connection.readAfter(uid);
            var position = new FolderPosition(path, validity, batch.lastUid());
            transactions.executeWithoutResult(status -> {
                var current = lockCurrent(MailFolder.OTHER, account, monitor);
                if (current == null || !Objects.equals(before, mapper.folderCursor(current.id(), path))) return;
                for (var message : batch.messages()) insertPolled(current, MailFolder.OTHER, position, message, monitor);
                mapper.markFolderRead(current.id(), path, validity, batch.lastUid());
            });
        } catch (ApiException error) {
            transactions.executeWithoutResult(status -> {
                var current = lockCurrent(MailFolder.OTHER, account, monitor);
                if (current != null && Objects.equals(before, mapper.folderCursor(current.id(), path))) {
                    mapper.markFolderError(current.id(), path, error.code());
                }
            });
            if (List.of("MAIL_AUTH_FAILED", "MAIL_TLS_FAILED", "MAIL_CONNECTION_TIMEOUT").contains(error.code())) throw error;
        }
    }

    private void recordDiscovery(MailboxAccountEntity account, MailboxMonitorEntity monitor, String error) {
        transactions.executeWithoutResult(status -> {
            if (lockCurrent(MailFolder.OTHER, account, monitor) != null) mapper.markFolderDiscovery(account.ownerId(), account.id(), error);
        });
    }

    private static FolderPosition position(MailboxAccountEntity account, MailFolder source) {
        if (source == MailFolder.INBOX) return new FolderPosition("INBOX", account.uidValidity(), account.lastUid());
        if (account.spamFolder() == null || account.spamUidValidity() == null || account.spamLastUid() == null) return null;
        return new FolderPosition(account.spamFolder(), account.spamUidValidity(), account.spamLastUid());
    }

    private void recordOutcome(MailFolder source, MailboxAccountEntity snapshot, MailboxMonitorEntity state,
                               FolderPosition cursor, List<MailImapGateway.Incoming> batch, String error) {
        transactions.executeWithoutResult(status -> {
            MailboxAccountEntity account = lockCurrent(source, snapshot, state);
            if (account == null || !Objects.equals(position(account, source), position(snapshot, source))) return;
            if (cursor != null) {
                for (MailImapGateway.Incoming incoming : batch) insertPolled(account, source, cursor, incoming, state);
                if (source == MailFolder.INBOX) {
                    mapper.markRead(account.ownerId(), account.id(), account.revision(), cursor.validity(), cursor.uid());
                } else {
                    mapper.markSpamRead(account.ownerId(), account.id(), account.revision(), cursor.path(), cursor.validity(), cursor.uid(), error);
                }
            }
            if (error != null) {
                if (source == MailFolder.INBOX) mapper.markConnection(account.ownerId(), account.id(), account.revision(), error);
                else if (cursor == null) mapper.markSpamConnection(account.ownerId(), account.id(), account.revision(), error);
            }
        });
    }

    private MailboxAccountEntity lockCurrent(MailFolder source, MailboxAccountEntity snapshot, MailboxMonitorEntity state) {
        // A scope change invalidates results from checks already in flight.
        MailboxMonitorEntity monitor = mapper.lockMonitor(snapshot.ownerId());
        if (monitor == null || monitor.generation() != state.generation()) return null;
        MailboxAccountEntity account = mapper.lockAccount(snapshot.ownerId(), snapshot.id());
        return available(account, source) && monitor.includes(account) && account.revision() == snapshot.revision() ? account : null;
    }

    private static boolean announces(MailboxAccountEntity account, MailboxMonitorEntity monitor, MailImapGateway.Incoming incoming) {
        // Initial history and normal mail share the same cursor. IMAP internal dates are precise to one second.
        return monitor.listening()
                && !incoming.receivedAt().isBefore(account.createdAt().truncatedTo(ChronoUnit.SECONDS).toInstant(ZoneOffset.UTC));
    }

    private void insertPolled(MailboxAccountEntity account, MailFolder source, FolderPosition cursor,
                              MailImapGateway.Incoming incoming, MailboxMonitorEntity monitor) {
        if (account.localClearedAt() != null && incoming.receivedAt().isBefore(account.localClearedAt().toInstant(ZoneOffset.UTC))) return;
        insert(account, source, cursor, incoming, announces(account, monitor, incoming));
    }

    private void insert(MailboxAccountEntity account, MailFolder source, FolderPosition cursor,
                        MailImapGateway.Incoming incoming, boolean newArrival) {
        MailContent.Decoded content = incoming.content();
        Set<String> configured = new HashSet<>(account.aliases().lines().toList());
        configured.add(account.email());
        List<String> recipients = content.recipients();
        List<String> generated = hme.matchRecipients(account.ownerId(), account.id(), recipients);
        String recipient = recipients.stream().filter(generated::contains).findFirst()
                .orElseGet(() -> recipients.stream().filter(configured::contains).findFirst().orElse(recipients.get(0)));
        LocalDateTime receivedAt = LocalDateTime.ofInstant(incoming.receivedAt(), ZoneOffset.UTC);
        mapper.insertMessage(account.ownerId(), account.id(), source.id(), cursor.path(), cursor.validity(), incoming.uid(),
                receivedAt, content.sender(), content.subject(),
                recipient, String.join("\n", content.recipients()), content.code(), content.body(), incoming.raw(),
                incoming.detailStatus(), String.join("\n", content.verificationLinks()), newArrival);
        long id = mapper.messageId(account.ownerId(), account.id(), cursor.path(), cursor.validity(), incoming.uid());
        for (String address : content.recipients()) mapper.insertRecipient(account.ownerId(), id, address);
        // Sent and draft copies can share the same To header. Other folders need explicit delivery evidence.
        List<String> delivered = source == MailFolder.OTHER
                ? generated.stream().filter(content.deliveryRecipients()::contains).toList() : generated;
        if (!delivered.isEmpty()) {
            boolean sheerId = MailContent.isSheerIdSender(content.sender());
            if (sheerId || incoming.hasImapArrivalTime()) {
                hme.consumeMatching(account.ownerId(), account.id(), delivered, receivedAt, sheerId);
            }
        }
    }

    private void retire(JobKey key, Job job) {
        job.retired = true;
        if (!job.running.compareAndSet(false, true)) return;
        Runnable cleanup = () -> {
            try {
                job.disconnect();
            } finally {
                jobs.remove(key, job);
            }
        };
        try {
            workers.execute(cleanup);
        } catch (RejectedExecutionException shuttingDown) {
            cleanup.run();
        }
    }

    @PreDestroy
    void shutdown() {
        jobs.forEach(this::retire);
        workers.shutdown();
    }

    private record JobKey(String accountId, MailFolder source) {}

    private record FolderPosition(String path, long validity, long uid) {}

    private static final class Job {
        final AtomicBoolean running = new AtomicBoolean();
        volatile Instant retryAfter = Instant.EPOCH;
        volatile boolean retired;
        volatile boolean manualWhileStopped;
        MailImapGateway.Connection connection;
        MailImapGateway.FolderSession folderSession;
        List<String> folders = List.of();
        Instant discoverAfter = Instant.EPOCH;
        int nextFolder;
        long revision;
        long generation;

        void disconnect() {
            if (connection != null) {
                connection.close();
                connection = null;
            }
            if (folderSession != null) {
                folderSession.close();
                folderSession = null;
                discoverAfter = Instant.EPOCH;
            }
        }
    }
}
