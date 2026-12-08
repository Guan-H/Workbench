package com.privatespace.modules.mailbox.service.impl;

import com.privatespace.common.exception.ApiException;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Alias;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.ClaimRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.ConnectRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.GenerateRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Job;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.PoolAddressesRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Status;
import com.privatespace.modules.mailbox.entity.MailboxHmeConnection;
import com.privatespace.modules.mailbox.entity.MailboxHmeJob;
import com.privatespace.modules.mailbox.mapper.MailboxHmeMapper;
import com.privatespace.modules.mailbox.mapper.MailboxMapper;
import com.privatespace.modules.mailbox.service.MailboxHmeService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
final class MailboxHmeServiceImpl implements MailboxHmeService {
    private static final Logger LOG = LoggerFactory.getLogger(MailboxHmeServiceImpl.class);
    private static final Set<String> IN_PROGRESS = Set.of("queued", "waiting", "auth_required");
    private static final Set<String> POOL_FILTERS = Set.of("all", "review", "available", "claimed", "awaiting", "consumed");
    private static final String ENCRYPTION_CONTEXT = "icloud-hme";
    private final MailboxHmeMapper mapper;
    private final MailboxMapper mailbox;
    private final MailboxHmeGateway gateway;
    private final MailCredentialCipher cipher;
    private final TransactionTemplate transactions;
    private final AtomicBoolean processing = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    MailboxHmeServiceImpl(MailboxHmeMapper mapper, MailboxMapper mailbox, MailboxHmeGateway gateway,
                          PlatformTransactionManager transactions,
                          @Value("${PRIVATE_SPACE_HME_ENCRYPTION_KEY:}") String key) {
        this.mapper = mapper;
        this.mailbox = mailbox;
        this.gateway = gateway;
        this.transactions = new TransactionTemplate(transactions);
        cipher = new MailCredentialCipher(key);
    }

    @Override
    public boolean directoryAvailable(int owner) {
        return available() || mapper.countAddresses(owner, "all") > 0;
    }

    @Override
    public Status status(int owner, int requestedPage, String filter) {
        if (!POOL_FILTERS.contains(filter)) throw new ApiException(400, "HME_INVALID_POOL_FILTER", "地址筛选条件无效。");
        var connection = mapper.connection(owner);
        var latest = mapper.latest(owner);
        Job job = latest == null ? null : new Job(latest.id(), latest.label(), latest.requestedCount(), latest.completedCount(),
                latest.state(), latest.error(), latest.nextAttemptAt().toInstant(ZoneOffset.UTC));
        int total = mapper.countAddresses(owner, filter);
        int page = Math.min(Math.max(requestedPage, 1), Math.max(1, (total + 14) / 15));
        String mailboxId = connection == null || mailbox.account(owner, connection.mailboxId()) == null
                ? null : connection.mailboxId();
        return new Status(available(), mailboxId, connection == null ? null : connection.region(),
                connection != null && connection.needsAuth(), job, mapper.addresses(owner, filter, (page - 1) * 15),
                page, total, mapper.countAvailable(owner));
    }

    @Override
    public Alias claim(int owner, ClaimRequest request) {
        String requestId = request.requestId().toString();
        String note = request.note() == null ? "" : request.note().strip();
        for (int attempt = 0; attempt < 10; attempt++) {
            Alias existing = mapper.claimedByRequest(owner, requestId);
            if (existing != null) return existing;
            String address = mapper.randomAvailable(owner);
            if (address == null) {
                // The same request may have taken the last address between the two reads.
                existing = mapper.claimedByRequest(owner, requestId);
                if (existing != null) return existing;
                throw new ApiException(409, "HME_POOL_EMPTY", "暂无可使用地址，请先生成或确认可用的旧地址。");
            }
            try {
                // Selection can race. The update claims one still-eligible row and the request ID is unique per owner.
                if (mapper.claimAddress(owner, address, requestId, note.isEmpty() ? null : note) > 0) {
                    return mapper.claimedByRequest(owner, requestId);
                }
            } catch (DuplicateKeyException collision) {
                existing = mapper.claimedByRequest(owner, requestId);
                if (existing != null) return existing;
                throw collision;
            }
        }
        Alias existing = mapper.claimedByRequest(owner, requestId);
        if (existing != null) return existing;
        throw new ApiException(409, "HME_POOL_BUSY", "地址正在被其他请求领取，请再试一次。");
    }

    @Override
    public int addToPool(int owner, PoolAddressesRequest request) {
        return mapper.addToPool(owner, normalizeAddresses(request.addresses()));
    }

    @Override
    public int markUsed(int owner, PoolAddressesRequest request) {
        return mapper.markUsed(owner, normalizeAddresses(request.addresses()));
    }

    @Override
    public List<String> exportAvailable(int owner, List<String> selectedAddresses) {
        return mapper.availableAddresses(owner, selectedAddresses == null ? null : normalizeAddresses(selectedAddresses));
    }

    private static List<String> normalizeAddresses(List<String> addresses) {
        return addresses.stream().map(address -> address.strip().toLowerCase(Locale.ROOT))
                .distinct().sorted().toList();
    }

    @Override
    public void connect(int owner, ConnectRequest request) {
        requireReady();
        if (mailbox.account(owner, request.mailboxId()) == null) throw mailboxMissing();
        String cookie = request.cookie().strip();
        if (!cookie.matches("[\\x20-\\x7e]+") || !cookie.contains("=")) {
            throw new ApiException(400, "HME_COOKIE_INVALID", "请输入 Apple 网页会话的 Cookie 请求头值。");
        }
        MailboxHmeGateway.Account apple;
        try {
            apple = gateway.account(request.region(), cookie);
        } catch (MailboxHmeGateway.Failure failure) {
            throw switch (failure.getMessage()) {
                case "auth_required" -> new ApiException(400, "HME_AUTH_REQUIRED", "Apple 会话无效或已过期，请重新登录 iCloud。");
                case "unavailable" -> new ApiException(400, "HME_NOT_AVAILABLE", "该 Apple 账号的隐藏邮件地址功能不可用。");
                case "region_mismatch" -> new ApiException(409, "HME_REGION_MISMATCH", "Apple 返回的服务地区与所选地区不一致，请按 iCloud 网页域名选择地区。");
                case "maildomain_unavailable" -> new ApiException(502, "HME_MAILDOMAIN_UNAVAILABLE", "Apple 网页会话已验证，但所选地区的隐藏邮件服务不可用。请核对 iCloud 网页域名和地区。");
                default -> new ApiException(502, "HME_APPLE_UNAVAILABLE", "暂时无法验证 Apple 会话，请稍后重试。");
            };
        }
        transactions.executeWithoutResult(status -> {
            if (mailbox.lockAccount(owner, request.mailboxId()) == null) throw mailboxMissing();
            var previous = mapper.lockConnection(owner);
            var latest = mapper.latest(owner);
            boolean sameAccount = previous != null && previous.appleIdentity().equals(apple.identity())
                    && previous.mailboxId().equals(request.mailboxId()) && previous.region().equals(request.region());
            if (latest != null && IN_PROGRESS.contains(latest.state()) && !sameAccount) {
                if (mailbox.account(owner, latest.mailboxId()) != null) {
                    throw new ApiException(409, "HME_JOB_IN_PROGRESS", "请使用原 Apple 账号和收件邮箱继续当前任务。");
                }
                mapper.stopForMissingMailbox(latest.id(), owner);
            }
            byte[] encrypted = cipher.encrypt(owner, request.mailboxId(), ENCRYPTION_CONTEXT, apple.identity(), cookie);
            mapper.saveConnection(new MailboxHmeConnection(owner, request.mailboxId(), request.region(),
                    apple.identity(), apple.partition(), encrypted, false));
            if (latest != null && sameAccount && "auth_required".equals(latest.state())) mapper.resume(latest.id(), owner);
        });
    }

    @Override
    public void generate(int owner, GenerateRequest request) {
        requireReady();
        transactions.executeWithoutResult(status -> {
            var connection = requireConnection(owner);
            var latest = mapper.latest(owner);
            if (latest != null && IN_PROGRESS.contains(latest.state())) {
                throw new ApiException(409, "HME_JOB_IN_PROGRESS", "已有批量生成任务在处理，请等待当前任务结束。");
            }
            mapper.enqueue(UUID.randomUUID().toString(), connection, request.label().strip(), request.count());
        });
    }

    @Override
    public void retry(int owner) {
        requireReady();
        transactions.executeWithoutResult(status -> {
            var connection = requireConnection(owner);
            var latest = mapper.latest(owner);
            if (latest == null || !"failed".equals(latest.state())
                    || !matches(latest, connection)) {
                throw new ApiException(409, "HME_RETRY_UNAVAILABLE", "当前没有可以重试的生成任务。");
            }
            mapper.resume(latest.id(), owner);
        });
    }

    @Scheduled(fixedDelay = 2000, initialDelay = 3000)
    void schedule() {
        if (!available() || !processing.compareAndSet(false, true)) return;
        worker.execute(() -> {
            try {
                processDue();
            } catch (RuntimeException failure) {
                LOG.warn("Unable to process the iCloud alias generation queue ({})", failure.getClass().getSimpleName());
            } finally {
                processing.set(false);
            }
        });
    }

    @PreDestroy
    void stop() {
        worker.shutdownNow();
    }

    private void processDue() {
        var due = mapper.due();
        if (due == null) return;
        String token = UUID.randomUUID().toString();
        if (mapper.claim(due.id(), token) == 0) return;
        var connection = mapper.connection(due.ownerId());
        if (connection == null || !matches(due, connection)
                || mailbox.account(due.ownerId(), due.mailboxId()) == null) {
            mapper.defer(due.id(), token, "failed", "mailbox_missing", due.failures(), 0);
            return;
        }
        if (connection.needsAuth()) {
            mapper.defer(due.id(), token, "auth_required", "auth_required", due.failures(), 0);
            return;
        }
        try {
            String cookie = cipher.decrypt(due.ownerId(), due.mailboxId(), ENCRYPTION_CONTEXT,
                    connection.appleIdentity(), connection.credential());
            if (due.candidate() == null) {
                String address = gateway.generate(connection.region(), connection.applePartition(), cookie);
                if (mapper.addressJob(due.ownerId(), address) != null) {
                    deferFailure(due, token, "upstream_unavailable", 0);
                    return;
                }
                mapper.recordCandidate(due.id(), token, address);
                return;
            }
            reserve(due, token, connection, cookie);
        } catch (MailboxHmeGateway.Failure failure) {
            if ("auth_required".equals(failure.getMessage())) {
                transactions.executeWithoutResult(status -> {
                    boolean rejected = mapper.markNeedsAuth(due.ownerId(), connection.credential()) > 0;
                    mapper.defer(due.id(), token, rejected ? "auth_required" : "queued",
                            rejected ? "auth_required" : null, due.failures(), 0);
                });
            } else {
                deferFailure(due, token, failure.getMessage(), failure.retryAfter());
            }
        } catch (ApiException invalidCredential) {
            mapper.defer(due.id(), token, "failed", "credential_unavailable", due.failures(), 0);
        }
    }

    private static boolean matches(MailboxHmeJob job, MailboxHmeConnection connection) {
        return job.mailboxId().equals(connection.mailboxId()) && job.appleIdentity().equals(connection.appleIdentity())
                && job.region().equals(connection.region());
    }

    private void reserve(MailboxHmeJob due, String token, MailboxHmeConnection connection, String cookie) {
        boolean alreadyReserved = due.reserveStarted()
                && gateway.lookup(connection.region(), connection.applePartition(), cookie, due.candidate());
        if (!alreadyReserved) {
            if (mapper.startReserve(due.id(), token) == 0) return;
            gateway.reserve(connection.region(), connection.applePartition(), cookie, due.candidate(), due.label());
        }
        transactions.executeWithoutResult(status -> {
            var claim = mapper.lockClaim(due.id(), token);
            if (claim == null) return;
            if (mapper.addressJob(due.ownerId(), due.candidate()) != null) {
                mapper.defer(due.id(), token, "failed", "duplicate", due.failures(), 0);
                return;
            }
            mapper.insertAddress(claim);
            mapper.completeAddress(due.id(), token);
        });
    }

    private void deferFailure(MailboxHmeJob due, String token, String error, int retryAfter) {
        if ("rate_limited".equals(error)) {
            mapper.deferRateLimited(due.id(), token, rateLimitDelaySeconds(due.rateLimitDelaySeconds(), retryAfter));
            return;
        }
        int failures = due.failures() + 1;
        mapper.defer(due.id(), token, failures < 3 ? "waiting" : "failed", error, failures, 30 * failures);
    }

    static int rateLimitDelaySeconds(int previousDelay, int retryAfter) {
        int minimum = retryAfter > 0 ? Math.max(30, retryAfter) : 1800;
        // Bound the local backoff while honoring longer delays given by Apple.
        int backoff = (int) Math.min(4 * 3600L, 2L * previousDelay);
        return Math.max(minimum, backoff);
    }

    private MailboxHmeConnection requireConnection(int owner) {
        var connection = mapper.lockConnection(owner);
        if (connection == null || connection.needsAuth()) {
            throw new ApiException(409, "HME_AUTH_REQUIRED", "请先连接有效的 iCloud 网页会话。");
        }
        if (mailbox.account(owner, connection.mailboxId()) == null) throw mailboxMissing();
        return connection;
    }

    @Override
    public boolean available() {
        return gateway.ready() && cipher.ready();
    }

    private void requireReady() {
        if (!available()) throw new ApiException(503, "HME_DISABLED", "当前工作台未配置 iCloud 隐藏邮件地址生成器。");
    }

    private static ApiException mailboxMissing() {
        return new ApiException(404, "HME_MAILBOX_MISSING", "请先添加 Apple 转发到的收件邮箱。");
    }
}
