package com.privatespace.modules.mailbox.service.impl;

import com.privatespace.common.exception.ApiException;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Alias;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.AppleAddress;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.AppleAddressPage;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.ClaimRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Connection;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.ConnectRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.ExportAddressesRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.GenerateRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Job;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.PoolAddressesRequest;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Status;
import com.privatespace.modules.mailbox.entity.MailboxHmeConnection;
import com.privatespace.modules.mailbox.entity.MailboxHmeJob;
import com.privatespace.modules.mailbox.mapper.MailboxHmeAppleMapper;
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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
final class MailboxHmeServiceImpl implements MailboxHmeService {
    private static final Logger LOG = LoggerFactory.getLogger(MailboxHmeServiceImpl.class);
    private static final Set<String> IN_PROGRESS = Set.of("queued", "waiting", "auth_required");
    private static final Set<String> POOL_FILTERS = Set.of("all", "review", "available", "claimed", "awaiting", "consumed");
    private static final Set<String> APPLE_FILTERS = Set.of("all", "active", "inactive", "deleted", "unknown");
    private static final int APPLE_PAGE_SIZE = 15;
    private static final String ENCRYPTION_CONTEXT = "icloud-hme";
    private final MailboxHmeMapper mapper;
    private final MailboxHmeAppleMapper apple;
    private final MailboxMapper mailbox;
    private final MailboxHmeGateway gateway;
    private final MailCredentialCipher cipher;
    private final TransactionTemplate transactions;
    private final AtomicBoolean processing = new AtomicBoolean();
    private final Set<Integer> directoryOperations = ConcurrentHashMap.newKeySet();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    MailboxHmeServiceImpl(MailboxHmeMapper mapper, MailboxHmeAppleMapper apple, MailboxMapper mailbox, MailboxHmeGateway gateway,
                          PlatformTransactionManager transactions,
                          @Value("${PRIVATE_SPACE_HME_ENCRYPTION_KEY:}") String key) {
        this.mapper = mapper;
        this.apple = apple;
        this.mailbox = mailbox;
        this.gateway = gateway;
        this.transactions = new TransactionTemplate(transactions);
        cipher = new MailCredentialCipher(key);
    }

    @Override
    public boolean directoryAvailable(int owner) {
        return available() || mapper.countAddresses(owner, "all", "", null) > 0;
    }

    @Override
    public Status status(int owner, int requestedPage, String filter, String query, String connectionId, String poolAccountId) {
        if (!POOL_FILTERS.contains(filter)) throw new ApiException(400, "HME_INVALID_POOL_FILTER", "地址筛选条件无效。");
        String search = addressSearch(query);
        var connections = mapper.connections(owner);
        Connection connection = connectionId == null ? connections.stream().findFirst().orElse(null)
                : connections.stream().filter(item -> item.id().equals(connectionId)).findFirst()
                        .orElseThrow(MailboxHmeServiceImpl::connectionMissing);
        var latest = connection == null ? null : mapper.latestForConnection(owner, connection.id());
        Job job = latest == null ? null : new Job(latest.id(), latest.label(), latest.requestedCount(), latest.completedCount(),
                latest.state(), latest.error(), latest.nextAttemptAt().toInstant(ZoneOffset.UTC));
        int total = mapper.countAddresses(owner, filter, search, poolAccountId);
        int page = Math.min(Math.max(requestedPage, 1), Math.max(1, (total + 14) / 15));
        String mailboxId = connection == null || mailbox.account(owner, connection.mailboxId()) == null
                ? null : connection.mailboxId();
        return new Status(available(), mailboxId, connection == null ? null : connection.region(),
                connection != null && connection.needsAuth(), connection == null ? null : connection.id(), connections,
                mapper.historicalAccountIds(owner), job, mapper.addresses(owner, filter, search, poolAccountId, (page - 1) * 15),
                page, total, mapper.countAvailable(owner, poolAccountId));
    }

    @Override
    public AppleAddressPage appleAddresses(int owner, int requestedPage, String filter, boolean poolUsedOnly, String query,
                                           String connectionId) {
        if (!APPLE_FILTERS.contains(filter)) throw new ApiException(400, "HME_APPLE_FILTER_INVALID", "Apple 地址筛选条件无效。");
        String search = addressSearch(query);
        return transactions.execute(transaction -> {
            var connection = mapper.connection(owner, connectionId);
            if (connection == null && connectionId != null) throw connectionMissing();
            if (connection == null) return new AppleAddressPage(List.of(), 1, 0, APPLE_PAGE_SIZE);
            String identity = connection.appleIdentity();
            int total = apple.count(owner, identity, filter, poolUsedOnly, search);
            int page = Math.min(Math.max(1, requestedPage), Math.max(1, (total + APPLE_PAGE_SIZE - 1) / APPLE_PAGE_SIZE));
            return new AppleAddressPage(apple.addresses(owner, identity, filter, poolUsedOnly, search,
                    APPLE_PAGE_SIZE, (page - 1) * APPLE_PAGE_SIZE), page, total, APPLE_PAGE_SIZE);
        });
    }

    private static String addressSearch(String query) {
        String search = query.strip().toLowerCase(Locale.ROOT);
        if (search.length() > 254) throw new ApiException(400, "HME_ADDRESS_QUERY_INVALID", "搜索内容最多 254 个字符。");
        return search;
    }

    @Override
    public void syncAppleAddresses(int owner, String connectionId) {
        manageAppleAddresses(owner, () -> {
            var connection = transactions.execute(transaction -> requireConnection(owner, connectionId));
            List<AppleAddress> aliases;
            try {
                aliases = gateway.directory(connection.region(), connection.applePartition(), directoryCredential(connection));
            } catch (MailboxHmeGateway.Failure failure) {
                throw directoryFailure(connection, failure);
            }
            transactions.executeWithoutResult(transaction -> {
                var current = requireConnection(owner, connection.id());
                if (!Arrays.equals(connection.credential(), current.credential())) {
                    throw new ApiException(409, "HME_APPLE_CONNECTION_CHANGED", "Apple 连接已变化，请重新同步列表。");
                }
                // Omission does not prove deletion and must not leave an unverified address eligible for the pool.
                apple.markUnverified(owner, connection.appleIdentity());
                for (var alias : aliases) apple.save(owner, connection.appleIdentity(), alias);
            });
        });
    }

    @Override
    public void changeAppleAddress(int owner, String id, boolean delete, String connectionId, boolean removeFromPool) {
        if (!id.matches("[A-Za-z0-9_-]{1,128}")) throw new ApiException(400, "HME_APPLE_ADDRESS_INVALID", "Apple 地址编号无效。");
        manageAppleAddresses(owner, () -> {
            var connection = transactions.execute(transaction -> requireConnection(owner, connectionId));
            String identity = connection.appleIdentity();
            String expected = delete ? "inactive" : "active";
            String cookie = directoryCredential(connection);
            // Only offer the address for a new claim after a positive result or a synchronised Apple state.
            if (apple.changeState(owner, identity, id, expected, "unknown") == 0) {
                throw new ApiException(409, "HME_APPLE_ADDRESS_CHANGED", "地址状态已变化，请同步列表后再操作。");
            }
            try {
                gateway.changeAddress(connection.region(), connection.applePartition(), cookie, identity, id, delete);
            } catch (MailboxHmeGateway.Failure failure) {
                if ("auth_required".equals(failure.getMessage()) || "rate_limited".equals(failure.getMessage())) {
                    apple.changeState(owner, identity, id, "unknown", expected);
                }
                throw directoryFailure(connection, failure);
            }
            transactions.executeWithoutResult(transaction -> {
                if (apple.changeState(owner, identity, id, "unknown", delete ? "deleted" : "inactive") != 1) {
                    throw new ApiException(409, "HME_APPLE_ADDRESS_CHANGED", "请同步 Apple 地址后核对操作结果。");
                }
                if (delete && removeFromPool) mapper.removeDeletedAppleAddress(owner, identity, id);
            });
        });
    }

    private String directoryCredential(MailboxHmeConnection connection) {
        return cipher.decrypt(connection.ownerId(), connection.mailboxId(), ENCRYPTION_CONTEXT,
                connection.appleIdentity(), connection.credential());
    }

    private void manageAppleAddresses(int owner, Runnable action) {
        requireReady();
        if (!directoryOperations.add(owner)) throw new ApiException(409, "HME_APPLE_BUSY", "已有 Apple 地址操作，请稍后再试。");
        try {
            action.run();
        } finally {
            directoryOperations.remove(owner);
        }
    }

    private ApiException directoryFailure(MailboxHmeConnection connection, MailboxHmeGateway.Failure failure) {
        return switch (failure.getMessage()) {
            case "auth_required" -> {
                mapper.markNeedsAuth(connection.ownerId(), connection.id(), connection.credential());
                yield new ApiException(409, "HME_AUTH_REQUIRED", "Apple 会话已失效，请更新授权后重新同步列表。");
            }
            case "rate_limited" -> new ApiException(429, "HME_APPLE_RATE_LIMITED", "Apple 暂时限制地址操作，请稍后再试。");
            default -> new ApiException(502, "HME_APPLE_UNAVAILABLE", "暂时无法确认 Apple 返回结果，请稍后同步列表。");
        };
    }

    @Override
    public Alias claim(int owner, ClaimRequest request) {
        String requestId = request.requestId().toString();
        String note = request.note() == null ? "" : request.note().strip();
        for (int attempt = 0; attempt < 10; attempt++) {
            Alias existing = mapper.claimedByRequest(owner, requestId);
            if (existing != null) return checkClaimAccount(existing, request.poolAccountId());
            String address = mapper.randomAvailable(owner, request.poolAccountId());
            if (address == null) {
                // The same request may have taken the last address between the two reads.
                existing = mapper.claimedByRequest(owner, requestId);
                if (existing != null) return checkClaimAccount(existing, request.poolAccountId());
                throw new ApiException(409, "HME_POOL_EMPTY", "暂无可使用地址，请先生成或确认可用的旧地址。");
            }
            try {
                // Selection can race. The update claims one still-eligible row and the request ID is unique per owner.
                if (mapper.claimAddress(owner, address, requestId, note.isEmpty() ? null : note) > 0) {
                    return mapper.claimedByRequest(owner, requestId);
                }
            } catch (DuplicateKeyException collision) {
                existing = mapper.claimedByRequest(owner, requestId);
                if (existing != null) return checkClaimAccount(existing, request.poolAccountId());
                throw collision;
            }
        }
        Alias existing = mapper.claimedByRequest(owner, requestId);
        if (existing != null) return checkClaimAccount(existing, request.poolAccountId());
        throw new ApiException(409, "HME_POOL_BUSY", "地址正在被其他请求领取，请再试一次。");
    }

    private static Alias checkClaimAccount(Alias alias, String poolAccountId) {
        if (poolAccountId != null && !poolAccountId.equals(alias.poolAccountId())) {
            throw new ApiException(409, "HME_CLAIM_REQUEST_CONFLICT", "该领取请求已用于其他 Apple 账号。");
        }
        return alias;
    }

    @Override
    public int removeFromPool(int owner, PoolAddressesRequest request) {
        return mapper.removeFromPool(owner, normalizeAddresses(request.addresses()), request.poolAccountId());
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
    public List<String> exportAvailable(int owner, List<String> selectedAddresses, String poolAccountId) {
        return mapper.availableAddresses(owner, selectedAddresses == null ? null : normalizeAddresses(selectedAddresses), poolAccountId);
    }

    @Override
    public String exportAndMarkUsed(int owner, ExportAddressesRequest request) {
        var selected = request.addresses() == null ? null : normalizeAddresses(request.addresses());
        String selectionKey = exportSelectionKey(selected, request.poolAccountId());
        String requestId = request.requestId().toString();
        return transactions.execute(transaction -> {
            // Keep the exact TXT alongside the state change so a lost download can safely be retried.
            mapper.prepareExport(owner, requestId, selectionKey);
            var receipt = mapper.exportReceipt(owner, requestId);
            if (!receipt.selectionKey().equals(selectionKey)) {
                throw new ApiException(409, "HME_EXPORT_REQUEST_CONFLICT", "这是另一批导出的编号，请使用原导出范围重试。");
            }
            if (receipt.contents() != null) return receipt.contents();
            var addresses = mapper.lockAvailableAddresses(owner, selected, request.poolAccountId());
            for (int index = 0; index < addresses.size(); index += 1000) {
                var part = addresses.subList(index, Math.min(index + 1000, addresses.size()));
                if (mapper.markUsed(owner, part) != part.size()) throw new IllegalStateException("Exported addresses changed while locked");
            }
            String contents = addresses.isEmpty() ? "" : String.join("\n", addresses) + "\n";
            mapper.completeExport(owner, requestId, contents);
            return contents;
        });
    }

    @Override
    public int markAvailableUsed(int owner, PoolAddressesRequest request) {
        var selected = normalizeAddresses(request.addresses());
        if (request.poolAccountId() == null) return mapper.markAvailableUsed(owner, selected);
        return transactions.execute(transaction -> {
            var eligible = mapper.lockAvailableAddresses(owner, selected, request.poolAccountId());
            return eligible.isEmpty() ? 0 : mapper.markAvailableUsed(owner, eligible);
        });
    }

    private static String exportSelectionKey(List<String> selected, String poolAccountId) {
        String text = selected == null ? "all" : "selected\n" + String.join("\n", selected);
        if (poolAccountId != null) text = poolAccountId + "\n" + text;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static List<String> normalizeAddresses(List<String> addresses) {
        return addresses.stream().map(address -> address.strip().toLowerCase(Locale.ROOT))
                .distinct().sorted().toList();
    }

    @Override
    public String connect(int owner, ConnectRequest request) {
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
        return transactions.execute(status -> {
            if (mailbox.lockAccount(owner, request.mailboxId()) == null) throw mailboxMissing();
            var previous = mapper.lockAppleIdentity(owner, apple.identity());
            if (request.connectionId() != null && (previous == null || !previous.id().equals(request.connectionId().toString()))) {
                throw new ApiException(409, "HME_APPLE_ACCOUNT_MISMATCH", "请使用所选 Apple 账号的 Cookie 更新授权。");
            }
            boolean sameBinding = previous != null && previous.mailboxId().equals(request.mailboxId())
                    && previous.region().equals(request.region());
            if (request.connectionId() == null && previous != null && !sameBinding) {
                throw new ApiException(409, "HME_APPLE_ACCOUNT_EXISTS", "此 Apple 账号已连接，请选中该账号后更新授权。");
            }
            var latest = mapper.latest(owner, apple.identity());
            boolean resumesJob = latest != null && latest.mailboxId().equals(request.mailboxId()) && latest.region().equals(request.region());
            if (latest != null && IN_PROGRESS.contains(latest.state()) && !resumesJob) {
                if (mailbox.account(owner, latest.mailboxId()) != null) {
                    throw new ApiException(409, "HME_JOB_IN_PROGRESS", "请使用原 Apple 账号和收件邮箱继续当前任务。");
                }
                mapper.stopForMissingMailbox(latest.id(), owner);
            }
            byte[] encrypted = cipher.encrypt(owner, request.mailboxId(), ENCRYPTION_CONTEXT, apple.identity(), cookie);
            String id = previous == null ? UUID.randomUUID().toString() : previous.id();
            String displayName = request.displayName() == null ? previous == null ? "" : previous.displayName() : request.displayName().strip();
            mapper.saveConnection(new MailboxHmeConnection(owner, id, request.mailboxId(), request.region(),
                    apple.identity(), apple.partition(), encrypted, displayName, false));
            if (resumesJob && "auth_required".equals(latest.state())) mapper.resume(latest.id(), owner);
            return id;
        });
    }

    @Override
    public void generate(int owner, GenerateRequest request, String connectionId) {
        requireReady();
        transactions.executeWithoutResult(status -> {
            var connection = requireConnection(owner, connectionId);
            var latest = mapper.latest(owner, connection.appleIdentity());
            if (latest != null && IN_PROGRESS.contains(latest.state())) {
                throw new ApiException(409, "HME_JOB_IN_PROGRESS", "已有批量生成任务在处理，请等待当前任务结束。");
            }
            mapper.enqueue(UUID.randomUUID().toString(), connection, request.label().strip(), request.count());
        });
    }

    @Override
    public void retry(int owner, String connectionId) {
        requireReady();
        transactions.executeWithoutResult(status -> {
            var connection = requireConnection(owner, connectionId);
            var latest = mapper.latest(owner, connection.appleIdentity());
            if (latest == null || !"failed".equals(latest.state())
                    || !matches(latest, connection)) {
                throw new ApiException(409, "HME_RETRY_UNAVAILABLE", "当前没有可以重试的生成任务。");
            }
            mapper.resume(latest.id(), owner);
        });
    }

    @Override
    public void cancelRetry(int owner, UUID id) {
        if (mapper.cancelWaitingRetry(id.toString(), owner) == 0) {
            throw new ApiException(409, "HME_CANCEL_RETRY_UNAVAILABLE", "任务状态已变化或已开始重试，请查看最新进度。");
        }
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
        var connection = mapper.byAppleIdentity(due.ownerId(), due.appleIdentity());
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
                    boolean rejected = mapper.markNeedsAuth(due.ownerId(), connection.id(), connection.credential()) > 0;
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

    private MailboxHmeConnection requireConnection(int owner, String connectionId) {
        var connection = mapper.lockConnection(owner, connectionId);
        if (connection == null && connectionId != null) throw connectionMissing();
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

    private static ApiException connectionMissing() {
        return new ApiException(404, "HME_CONNECTION_MISSING", "找不到所选 Apple 账号，请重新选择。");
    }
}
