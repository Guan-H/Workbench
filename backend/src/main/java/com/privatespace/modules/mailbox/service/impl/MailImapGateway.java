package com.privatespace.modules.mailbox.service.impl;

import com.privatespace.common.exception.ApiException;
import com.privatespace.modules.mailbox.entity.MailFolder;
import com.privatespace.modules.mailbox.entity.MailProvider;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.FetchProfile;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.UIDFolder;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.eclipse.angus.mail.imap.IMAPMessage;
import org.eclipse.angus.mail.imap.IMAPStore;
import org.eclipse.angus.mail.imap.SortTerm;
import org.springframework.stereotype.Component;

import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocketFactory;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.function.Function;

/** Opens mailbox folders with EXAMINE and fetches message bodies with PEEK. */
@Component
final class MailImapGateway {
    private static final int MAX_RAW_BYTES = 8 * 1024 * 1024;
    private static final int BATCH_SIZE = 20;
    private static final int UID_WINDOW = 128;
    private static final int MAX_BATCH_BYTES = 12 * 1024 * 1024;
    private static final Set<String> SPAM_NAMES = Set.of(
            "junk", "spam", "junk e-mail", "junk email", "垃圾邮件", "垃圾郵件", "垃圾箱");
    private final Function<MailProvider, Endpoint> endpoints;
    private final SSLSocketFactory testSocketFactory;

    MailImapGateway() {
        this(provider -> new Endpoint(provider.host(), 993), null);
    }

    MailImapGateway(Function<MailProvider, Endpoint> endpoints, SSLSocketFactory testSocketFactory) {
        this.endpoints = endpoints;
        this.testSocketFactory = testSocketFactory;
    }

    record Endpoint(String host, int port) {}

    record Cursor(long uidValidity, long lastUid) {}

    record Incoming(long uid, Instant receivedAt, boolean hasImapArrivalTime, MailContent.Decoded content, byte[] raw, String detailStatus) {}

    record ReadBatch(long lastUid, List<Incoming> messages) {}

    record FolderPaths(List<String> paths, boolean truncated) {}

    record HistoryFolder(String path, MailFolder source) {}

    record LatestMessage(HistoryFolder folder, long uidValidity, Incoming incoming) {}

    private record MessageReference(long uid, Instant receivedAt) {
        boolean newerThan(MessageReference other) {
            return other == null || receivedAt.isAfter(other.receivedAt)
                    || (receivedAt.equals(other.receivedAt) && uid > other.uid);
        }
    }

    Connection open(MailProvider provider, String address, String credential) {
        return open(provider, address, credential, MailFolder.INBOX);
    }

    Connection open(MailProvider provider, String address, String credential, MailFolder source) {
        FolderSession login = connect(provider, address, credential);
        try {
            String path = "INBOX";
            if (source == MailFolder.SPAM) {
                IMAPFolder spam = findSpam(login.listSelectable(), provider);
                if (spam == null) throw new ApiException(422, "MAIL_SPAM_UNAVAILABLE", "邮箱未通过 IMAP 提供垃圾邮件文件夹。");
                path = spam.getFullName();
            }
            return login.open(path, true);
        } catch (ApiException error) {
            login.close();
            throw error;
        }
    }

    FolderSession connect(MailProvider provider, String address, String credential) {
        Endpoint destination = endpoints.apply(provider);
        Properties settings = new Properties();
        settings.setProperty("mail.imaps.ssl.checkserveridentity", "true");
        settings.setProperty("mail.imaps.ssl.protocols", "TLSv1.3 TLSv1.2");
        settings.setProperty("mail.imaps.connectiontimeout", "4500");
        settings.setProperty("mail.imaps.timeout", "6000");
        settings.setProperty("mail.imaps.writetimeout", "6000");
        settings.setProperty("mail.imaps.peek", "true");
        settings.setProperty("mail.imaps.auth.xoauth2.disable", "true");
        settings.setProperty("mail.debug", "false");
        if (testSocketFactory != null) settings.put("mail.imaps.ssl.socketFactory", testSocketFactory);
        Session session = Session.getInstance(settings);
        IMAPStore store = null;
        try {
            store = (IMAPStore) session.getStore("imaps");
            String username = provider.imapUsername(address);
            try {
                store.connect(destination.host(), destination.port(), username, credential);
            } catch (AuthenticationFailedException rejected) {
                if (username.equals(address)) throw rejected;
                // Apple documents the full address as the fallback after the mailbox name.
                close(null, store);
                store = (IMAPStore) session.getStore("imaps");
                store.connect(destination.host(), destination.port(), address, credential);
            }
            return new FolderSession(session, store, address);
        } catch (MessagingException error) {
            close(null, store);
            throw failure(error);
        }
    }

    private static IMAPFolder findSpam(List<IMAPFolder> folders, MailProvider provider) {
        IMAPFolder named = null;
        for (IMAPFolder folder : folders) {
            if (folder.getFullName().length() > 700) continue;
            String[] attributes;
            try {
                attributes = folder.getAttributes();
            } catch (MessagingException error) {
                throw failure(error);
            }
            if (Arrays.stream(attributes).anyMatch("\\Junk"::equalsIgnoreCase)) return folder;

            String fullName = folder.getFullName().toLowerCase(Locale.ROOT);
            String name = folder.getName().toLowerCase(Locale.ROOT);
            boolean gmailNamespace = provider == MailProvider.GMAIL
                    && (fullName.startsWith("[gmail]/") || fullName.startsWith("[google mail]/"));
            if (named == null && SPAM_NAMES.contains(name) && (name.equals(fullName) || gmailNamespace)) {
                named = folder;
            }
        }
        return named;
    }

    static final class FolderSession implements AutoCloseable {
        private final Session session;
        private final IMAPStore store;
        private final String address;

        private FolderSession(Session session, IMAPStore store, String address) {
            this.session = session;
            this.store = store;
            this.address = address;
        }

        FolderPaths otherPaths(MailProvider provider, boolean separateSpam) {
            List<IMAPFolder> folders = listSelectable();
            IMAPFolder spam = separateSpam ? findSpam(folders, provider) : null;
            List<String> paths = folders.stream().map(Folder::getFullName)
                    .filter(path -> spam == null || !path.equals(spam.getFullName())).distinct().sorted().toList();
            return new FolderPaths(paths.stream().filter(path -> path.length() <= 700).toList(),
                    paths.stream().anyMatch(path -> path.length() > 700));
        }

        List<HistoryFolder> historyFolders(MailProvider provider) {
            List<IMAPFolder> folders = listSelectable();
            IMAPFolder spam = findSpam(folders, provider);
            String spamPath = spam == null ? null : spam.getFullName();
            List<HistoryFolder> result = new ArrayList<>();
            result.add(new HistoryFolder("INBOX", MailFolder.INBOX));
            for (IMAPFolder folder : folders) {
                String path = folder.getFullName();
                if (path.length() > 700) {
                    throw new ApiException(422, "MAIL_FOLDER_PATH_TOO_LONG", "邮箱有路径过长的文件夹，无法完整补收。");
                }
                result.add(new HistoryFolder(path, path.equals(spamPath) ? MailFolder.SPAM : MailFolder.OTHER));
            }
            return result.stream().distinct().toList();
        }

        LatestMessage latest(MailProvider provider) {
            HistoryFolder selected = null;
            MessageReference best = null;
            long validity = 0;
            for (var folder : historyFolders(provider)) {
                try (var connection = open(folder.path(), false)) {
                    var candidate = connection.latestReference();
                    if (candidate != null && candidate.newerThan(best)) {
                        selected = folder;
                        best = candidate;
                        validity = connection.uidValidity();
                    }
                }
            }
            if (best == null) return null;
            try (var connection = open(selected.path(), false)) {
                return new LatestMessage(selected, validity, connection.readLatest(best.uid(), validity));
            }
        }

        private List<IMAPFolder> listSelectable() {
            try {
                List<IMAPFolder> folders = new ArrayList<>();
                for (Folder listed : store.getDefaultFolder().list("*")) {
                    if (!(listed instanceof IMAPFolder folder) || folder.getFullName().isEmpty()
                            || "INBOX".equalsIgnoreCase(folder.getFullName())) continue;
                    if (Arrays.stream(folder.getAttributes()).noneMatch(attribute ->
                            "\\Noselect".equalsIgnoreCase(attribute) || "\\NonExistent".equalsIgnoreCase(attribute))
                            && (folder.getType() & Folder.HOLDS_MESSAGES) != 0) {
                        folders.add(folder);
                    }
                }
                return folders;
            } catch (MessagingException error) {
                throw failure(error);
            }
        }

        Connection open(String path, boolean closeStore) {
            IMAPFolder folder = null;
            try {
                folder = (IMAPFolder) store.getFolder(path);
                folder.open(Folder.READ_ONLY);
                return new Connection(session, closeStore ? store : null, folder, address);
            } catch (MessagingException error) {
                MailImapGateway.close(folder, null);
                throw failure(error);
            }
        }

        @Override
        public void close() {
            MailImapGateway.close(null, store);
        }
    }

    static final class Connection implements AutoCloseable {
        private final Session session;
        private final IMAPStore store;
        private final IMAPFolder inbox;
        private final String address;

        private Connection(Session session, IMAPStore store, IMAPFolder inbox, String address) {
            this.session = session;
            this.store = store;
            this.inbox = inbox;
            this.address = address;
        }

        Cursor currentEnd() {
            try {
                long nextUid = inbox.getUIDNext();
                long lastUid = nextUid > 0 ? nextUid - 1 : 0;
                if (nextUid < 1 && inbox.getMessageCount() > 0) {
                    lastUid = inbox.getUID(inbox.getMessage(inbox.getMessageCount()));
                }
                return new Cursor(inbox.getUIDValidity(), lastUid);
            } catch (MessagingException error) {
                throw failure(error);
            }
        }

        Cursor initialPosition(boolean includeHistory) {
            return includeHistory ? new Cursor(uidValidity(), 0L) : currentEnd();
        }

        String folderName() {
            return inbox.getFullName();
        }

        long uidValidity() {
            try {
                return inbox.getUIDValidity();
            } catch (MessagingException error) {
                throw failure(error);
            }
        }

        private MessageReference latestReference() {
            try {
                int count = inbox.getMessageCount();
                if (count == 0) return null;
                if (((IMAPStore) inbox.getStore()).hasCapability("SORT")) {
                    for (Message message : inbox.getSortedMessages(new SortTerm[]{SortTerm.REVERSE, SortTerm.ARRIVAL})) {
                        if (message != null && !message.isExpunged()) return reference(message);
                    }
                    return null;
                }
                // Some providers lack SORT. Scan arrival metadata in batches and fetch just the chosen body later.
                FetchProfile metadata = new FetchProfile();
                metadata.add(FetchProfile.Item.ENVELOPE);
                metadata.add(UIDFolder.FetchProfileItem.UID);
                MessageReference latest = null;
                for (int start = 1; start <= count; start += UID_WINDOW) {
                    Message[] messages = inbox.getMessages(start, Math.min(start + UID_WINDOW - 1, count));
                    inbox.fetch(messages, metadata);
                    for (Message message : messages) {
                        if (message == null || message.isExpunged()) continue;
                        var candidate = reference(message);
                        if (candidate.newerThan(latest)) latest = candidate;
                    }
                }
                return latest;
            } catch (MessagingException error) {
                throw failure(error);
            }
        }

        private MessageReference reference(Message message) throws MessagingException {
            Date date = message.getReceivedDate();
            return new MessageReference(inbox.getUID(message), date == null ? Instant.EPOCH : date.toInstant());
        }

        private Incoming readLatest(long uid, long validity) {
            try {
                if (inbox.getUIDValidity() == validity) {
                    Message message = inbox.getMessageByUID(uid);
                    if (message instanceof IMAPMessage current && !current.isExpunged()) return read(uid, current);
                }
                throw new ApiException(409, "MAIL_BACKFILL_LATEST_CHANGED", "邮箱内最新邮件已变化，请重新补收。");
            } catch (MessagingException | IOException error) {
                throw failure(error);
            }
        }

        ReadBatch readAfter(long lastUid) {
            return readAfter(lastUid, null);
        }

        ReadBatch readAfter(long lastUid, Long targetUid) {
            try {
                long limit = targetUid == null ? Long.MAX_VALUE : targetUid;
                if (lastUid >= limit) return new ReadBatch(lastUid, List.of());
                int count = inbox.getMessageCount();
                if (count == 0) return new ReadBatch(targetUid == null ? lastUid : limit, List.of());
                long newest = inbox.getUID(inbox.getMessage(count));
                if (newest <= lastUid) return new ReadBatch(targetUid == null ? lastUid : limit, List.of());
                // Skip UIDs before the first surviving message without advancing beyond the known newest UID.
                long start = Math.max(lastUid + 1, inbox.getUID(inbox.getMessage(1)));
                if (start > Math.min(newest, limit)) return new ReadBatch(targetUid == null ? lastUid : limit, List.of());
                long end = Math.min(Math.min(newest, limit), start + UID_WINDOW - 1);
                List<Pending> pending = new ArrayList<>();
                for (Message message : inbox.getMessagesByUID(start, end)) {
                    if (message == null || message.isExpunged()) continue;
                    long uid = inbox.getUID(message);
                    if (uid >= start && uid <= end) pending.add(new Pending(uid, (IMAPMessage) message));
                }
                pending.sort(Comparator.comparingLong(Pending::uid));
                List<Incoming> batch = new ArrayList<>();
                int rawBytes = 0;
                long processed = lastUid;
                for (Pending item : pending.subList(0, Math.min(pending.size(), BATCH_SIZE))) {
                    Incoming next = read(item.uid(), item.message());
                    batch.add(next);
                    processed = item.uid();
                    if (next.raw() != null) rawBytes += next.raw().length;
                    if (rawBytes >= MAX_BATCH_BYTES) break;
                }
                if (batch.size() < pending.size()) return new ReadBatch(processed, batch);
                // Deleted messages can leave a gap between the newest live UID and the saved snapshot boundary.
                return new ReadBatch(targetUid != null && end == newest ? limit : end, batch);
            } catch (MessagingException | IOException error) {
                throw failure(error);
            }
        }

        private Incoming read(long uid, IMAPMessage message) throws MessagingException, IOException {
            Date received = message.getReceivedDate();
            boolean hasImapArrivalTime = received != null;
            Instant time = hasImapArrivalTime ? received.toInstant() : Instant.now();
            byte[] raw;
            if (message.getSize() <= MAX_RAW_BYTES) {
                message.setPeek(true);
                try (var source = message.getMimeStream()) {
                    raw = source.readNBytes(MAX_RAW_BYTES + 1);
                }
            } else {
                raw = null;
            }
            if (raw == null || raw.length > MAX_RAW_BYTES) {
                return new Incoming(uid, time, hasImapArrivalTime, MailContent.decode(session, null, message, address, true),
                        null, "too-large");
            }
            try {
                return new Incoming(uid, time, hasImapArrivalTime, MailContent.decode(session, raw, message, address, false),
                        raw, "available");
            } catch (MessagingException | IOException | RuntimeException malformed) {
                return new Incoming(uid, time, hasImapArrivalTime, MailContent.decode(session, null, message, address, true),
                        raw, "decode-failed");
            }
        }

        @Override
        public void close() {
            MailImapGateway.close(inbox, store);
        }

        private record Pending(long uid, IMAPMessage message) {}
    }

    private static void close(IMAPFolder inbox, IMAPStore store) {
        try {
            if (inbox != null && inbox.isOpen()) inbox.close(false);
        } catch (MessagingException ignored) {
            // A disconnected folder may already be gone.
        } finally {
            try {
                if (store != null) store.close();
            } catch (MessagingException ignored) {
                // The transport cannot be reused after closing.
            }
        }
    }

    private static ApiException failure(Exception error) {
        if (error instanceof AuthenticationFailedException) {
            return new ApiException(422, "MAIL_AUTH_FAILED", "邮箱拒绝登录。请检查邮箱地址、专用凭据和 IMAP 开启状态。");
        }
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException || cause instanceof UnknownHostException) {
                return new ApiException(502, "MAIL_CONNECTION_TIMEOUT", "邮箱服务器暂时无法连接或响应超时。");
            }
            if (cause instanceof SSLException) {
                return new ApiException(502, "MAIL_TLS_FAILED", "未能建立通过证书校验的邮箱加密连接。");
            }
        }
        return new ApiException(502, "MAIL_CONNECTION_FAILED", "无法读取邮箱，请检查 IMAP 权限和服务器连接。");
    }
}
