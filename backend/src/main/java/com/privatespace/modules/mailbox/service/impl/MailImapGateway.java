package com.privatespace.modules.mailbox.service.impl;

import com.privatespace.common.exception.ApiException;
import com.privatespace.modules.mailbox.entity.MailFolder;
import com.privatespace.modules.mailbox.entity.MailProvider;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.UIDFolder;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.eclipse.angus.mail.imap.IMAPMessage;
import org.eclipse.angus.mail.imap.IMAPStore;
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

    record Incoming(long uid, Instant receivedAt, MailContent.Decoded content, byte[] raw, String detailStatus) {}

    Connection open(MailProvider provider, String address, String credential) {
        return open(provider, address, credential, MailFolder.INBOX);
    }

    Connection open(MailProvider provider, String address, String credential, MailFolder source) {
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
        IMAPFolder folder = null;
        try {
            store = (IMAPStore) session.getStore("imaps");
            store.connect(destination.host(), destination.port(), address, credential);
            folder = source == MailFolder.INBOX ? (IMAPFolder) store.getFolder("INBOX") : findSpam(store, provider);
            folder.open(Folder.READ_ONLY);
            return new Connection(session, store, folder, address);
        } catch (MessagingException error) {
            close(folder, store);
            throw failure(error);
        } catch (ApiException error) {
            close(folder, store);
            throw error;
        }
    }

    private static IMAPFolder findSpam(IMAPStore store, MailProvider provider) throws MessagingException {
        IMAPFolder named = null;
        for (Folder listed : store.getDefaultFolder().list("*")) {
            if (!(listed instanceof IMAPFolder folder) || folder.getFullName().length() > 255
                    || "INBOX".equalsIgnoreCase(folder.getFullName())) continue;
            String[] attributes = folder.getAttributes();
            if (Arrays.stream(attributes).anyMatch("\\Noselect"::equalsIgnoreCase)) continue;
            if (Arrays.stream(attributes).anyMatch("\\Junk"::equalsIgnoreCase)) return folder;

            String fullName = folder.getFullName().toLowerCase(Locale.ROOT);
            String name = folder.getName().toLowerCase(Locale.ROOT);
            boolean gmailNamespace = provider == MailProvider.GMAIL
                    && (fullName.startsWith("[gmail]/") || fullName.startsWith("[google mail]/"));
            if (named == null && SPAM_NAMES.contains(name) && (name.equals(fullName) || gmailNamespace)) {
                named = folder;
            }
        }
        if (named != null) return named;
        throw new ApiException(422, "MAIL_SPAM_UNAVAILABLE", "邮箱未通过 IMAP 提供垃圾邮件文件夹。");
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

        List<Incoming> readAfter(long lastUid) {
            try {
                List<Pending> pending = new ArrayList<>();
                for (Message message : inbox.getMessagesByUID(lastUid + 1, UIDFolder.LASTUID)) {
                    long uid = inbox.getUID(message);
                    // An IMAP range ending in * may still return the last message when its UID is too small.
                    if (uid > lastUid) pending.add(new Pending(uid, (IMAPMessage) message));
                }
                pending.sort(Comparator.comparingLong(Pending::uid));
                List<Incoming> batch = new ArrayList<>();
                int rawBytes = 0;
                for (Pending item : pending.subList(0, Math.min(pending.size(), BATCH_SIZE))) {
                    Incoming next = read(item.uid(), item.message());
                    batch.add(next);
                    if (next.raw() != null) rawBytes += next.raw().length;
                    if (rawBytes >= MAX_BATCH_BYTES) break;
                }
                return batch;
            } catch (MessagingException | IOException error) {
                throw failure(error);
            }
        }

        private Incoming read(long uid, IMAPMessage message) throws MessagingException, IOException {
            Date received = message.getReceivedDate();
            Instant time = received == null ? Instant.now() : received.toInstant();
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
                return new Incoming(uid, time, MailContent.decode(session, null, message, address, true),
                        null, "too-large");
            }
            try {
                return new Incoming(uid, time, MailContent.decode(session, raw, message, address, false),
                        raw, "available");
            } catch (MessagingException | IOException | RuntimeException malformed) {
                return new Incoming(uid, time, MailContent.decode(session, null, message, address, true),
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
        return new ApiException(502, "MAIL_CONNECTION_FAILED", "无法读取邮箱收件箱，请检查 IMAP 权限和服务器连接。");
    }
}
