package com.privatespace.modules.mailbox.service.impl;

import com.privatespace.common.exception.ApiException;
import com.privatespace.modules.mailbox.entity.MailFolder;
import com.privatespace.modules.mailbox.entity.MailProvider;
import com.privatespace.modules.mailbox.entity.MailboxAccountEntity;
import com.privatespace.modules.mailbox.entity.MailboxMonitorEntity;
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

/** Each selected folder has its own in-flight check and connection. */
@Component
final class MailboxPoller {
    private static final Logger LOG = LoggerFactory.getLogger(MailboxPoller.class);
    private final MailboxMapper mapper;
    private final MailImapGateway imap;
    private final MailCredentialCipher cipher;
    private final TransactionTemplate transactions;
    private final Map<JobKey, Job> jobs = new ConcurrentHashMap<>();
    private final ExecutorService workers = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "mailbox-imap");
        thread.setDaemon(true);
        return thread;
    });

    MailboxPoller(MailboxMapper mapper, MailImapGateway imap, MailCredentialCipher cipher,
                  PlatformTransactionManager manager) {
        this.mapper = mapper;
        this.imap = imap;
        this.cipher = cipher;
        transactions = new TransactionTemplate(manager);
    }

    @Scheduled(fixedRate = 3000, initialDelay = 1500)
    void schedule() {
        if (!cipher.ready()) return;
        Map<Integer, MailboxMonitorEntity> monitors = new HashMap<>();
        mapper.activeMonitors().forEach(monitor -> monitors.put(monitor.ownerId(), monitor));
        Set<JobKey> active = new HashSet<>();
        for (MailboxAccountEntity account : mapper.enabledAccounts()) {
            MailboxMonitorEntity monitor = monitors.get(account.ownerId());
            if (monitor != null) {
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
        if (!cipher.ready()) return;
        MailboxMonitorEntity monitor = mapper.monitor(owner);
        if (monitor == null || (!manual && !monitor.listening())) return;
        for (MailboxAccountEntity account : mapper.accounts(owner)) {
            if (!account.enabled()) continue;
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

    private List<JobKey> keys(MailboxAccountEntity account) {
        JobKey inbox = new JobKey(account.id(), MailFolder.INBOX);
        return account.watchSpam() ? List.of(inbox, new JobKey(account.id(), MailFolder.SPAM)) : List.of(inbox);
    }

    private void dispatch(JobKey key, MailboxAccountEntity account, MailboxMonitorEntity monitor, boolean manual) {
        Job job = jobs.computeIfAbsent(key, ignored -> new Job());
        if (job.retired || (!manual && Instant.now().isBefore(job.retryAfter))
                || !job.running.compareAndSet(false, true)) return;
        job.manualWhileStopped = !monitor.listening();
        workers.execute(() -> {
            try {
                if (!job.retired) check(job, key.source(), account, monitor);
            } catch (ApiException error) {
                job.disconnect();
                if (List.of("MAIL_AUTH_FAILED", "MAIL_TLS_FAILED").contains(error.code())) {
                    // Avoid repeated credential failures against a provider every three seconds.
                    job.retryAfter = Instant.now().plusSeconds(30);
                } else if ("MAIL_SPAM_UNAVAILABLE".equals(error.code())) {
                    job.retryAfter = Instant.now().plusSeconds(60);
                }
                try {
                    recordOutcome(key.source(), account, monitor, null, List.of(), error.code());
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

    private void check(Job job, MailFolder source, MailboxAccountEntity scheduled, MailboxMonitorEntity monitor) {
        MailboxAccountEntity current = mapper.account(scheduled.ownerId(), scheduled.id());
        if (!available(current, source) || current.revision() != scheduled.revision()) return;
        MailboxMonitorEntity state = mapper.monitor(current.ownerId());
        if (state == null || state.generation() != monitor.generation()) return;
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
            // First access or a changed remote folder establishes a baseline without importing old mail.
            MailImapGateway.Cursor baseline = job.connection.currentEnd();
            recordOutcome(source, current, state, new FolderPosition(path, baseline.uidValidity(), baseline.lastUid()),
                    List.of(), previous == null ? null : "MAIL_UID_RESET");
            job.retryAfter = Instant.EPOCH;
            return;
        }
        List<MailImapGateway.Incoming> batch = job.connection.readAfter(previous.uid());
        long next = batch.isEmpty() ? previous.uid() : batch.get(batch.size() - 1).uid();
        recordOutcome(source, current, state, new FolderPosition(path, validity, next), batch, null);
        job.retryAfter = Instant.EPOCH;
    }

    private static boolean available(MailboxAccountEntity account, MailFolder source) {
        return account != null && account.enabled() && (source == MailFolder.INBOX || account.watchSpam());
    }

    private static FolderPosition position(MailboxAccountEntity account, MailFolder source) {
        if (source == MailFolder.INBOX) return new FolderPosition("INBOX", account.uidValidity(), account.lastUid());
        if (account.spamFolder() == null || account.spamUidValidity() == null || account.spamLastUid() == null) return null;
        return new FolderPosition(account.spamFolder(), account.spamUidValidity(), account.spamLastUid());
    }

    private void recordOutcome(MailFolder source, MailboxAccountEntity snapshot, MailboxMonitorEntity state,
                               FolderPosition cursor, List<MailImapGateway.Incoming> batch, String error) {
        transactions.executeWithoutResult(status -> {
            MailboxMonitorEntity monitor = mapper.lockMonitor(snapshot.ownerId());
            MailboxAccountEntity account = mapper.lockAccount(snapshot.ownerId(), snapshot.id());
            // Discard results from a check started before a stop, edit, removal, or pause.
            if (monitor == null || !available(account, source)
                    || monitor.generation() != state.generation() || account.revision() != snapshot.revision()
                    || !Objects.equals(position(account, source), position(snapshot, source))) return;
            if (cursor != null) {
                for (MailImapGateway.Incoming incoming : batch) insert(account, source, cursor, incoming);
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

    private void insert(MailboxAccountEntity account, MailFolder source, FolderPosition cursor, MailImapGateway.Incoming incoming) {
        MailContent.Decoded content = incoming.content();
        Set<String> configured = new HashSet<>(account.aliases().lines().toList());
        configured.add(account.email());
        String recipient = content.recipients().stream().filter(configured::contains).findFirst()
                .orElse(content.recipients().get(0));
        mapper.insertMessage(account.ownerId(), account.id(), source.id(), cursor.path(), cursor.validity(), incoming.uid(),
                LocalDateTime.ofInstant(incoming.receivedAt(), ZoneOffset.UTC), content.sender(), content.subject(),
                recipient, String.join("\n", content.recipients()), content.code(), content.body(), incoming.raw(),
                incoming.detailStatus(), String.join("\n", content.verificationLinks()));
        long id = mapper.messageId(account.ownerId(), account.id(), cursor.path(), cursor.validity(), incoming.uid());
        for (String address : content.recipients()) mapper.insertRecipient(account.ownerId(), id, address);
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
        long revision;
        long generation;

        void disconnect() {
            if (connection != null) {
                connection.close();
                connection = null;
            }
        }
    }
}
