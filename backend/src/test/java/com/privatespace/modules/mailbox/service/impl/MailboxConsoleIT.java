package com.privatespace.modules.mailbox.service.impl;

import com.icegreen.greenmail.user.GreenMailUser;
import com.icegreen.greenmail.util.DummySSLServerSocketFactory;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.AppleAddress;
import com.privatespace.modules.mailbox.entity.MailboxHmeConnection;
import com.privatespace.modules.mailbox.mapper.MailboxHmeAppleMapper;
import com.privatespace.modules.mailbox.mapper.MailboxHmeMapper;
import db.migration.V53__backfill_sheerid_alias_usage;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.Message.RecipientType;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.net.CookieManager;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs the mailbox through Spring HTTP, Flyway/MySQL, and two local TLS IMAP servers. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MailboxConsoleIT {
    static final String FIRST = "alpha@workbench.test";
    static final String SECOND = "beta@workbench.test";
    static final String BROWSER_ACCOUNT = "browser@workbench.test";
    static final String BATCH_ACCOUNT = "batch@workbench.test";
    static final String BROWSER_POOL_ALIAS = "pool-browser-new@private.icloud.com";
    static final String FIRST_APPLE = "10000000-0000-4000-8000-000000000001";
    static final String SECOND_APPLE = "10000000-0000-4000-8000-000000000002";
    static final String ALIAS = "alias@workbench.test";
    static final String SECRET = "imap-fixture-" + UUID.randomUUID();
    static final String WEB_PASSWORD = "web-fixture-" + UUID.randomUUID();
    static final String SETUP_TOKEN = UUID.randomUUID().toString();
    static final String HME_KEY = Base64.getEncoder().encodeToString(UUID.randomUUID().toString().substring(0, 32).getBytes(StandardCharsets.UTF_8));
    static final String LINK = "https://services.sheerid.com/verify/workbench-local-example?token=mail-fixture%2Bvalue&source=console";
    @TempDir
    static Path storage;
    static GreenMail first;
    static GreenMail second;
    static SSLSocketFactory trust;
    static int webPort;

    @LocalServerPort
    int apiPort;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ObjectMapper json;
    @Autowired
    MailboxHmeMapper hme;
    @Autowired
    MailboxHmeAppleMapper appleDirectory;
    @Autowired
    TransactionTemplate transactions;

    final HttpClient http = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        String db = System.getenv("IT_DB_URL");
        if (db == null || !db.matches("jdbc:mysql://127\\.0\\.0\\.1:\\d+/private_space_it(?:\\?.*)?")) {
            throw new IllegalStateException("Dedicated local private_space_it database is required");
        }
        startImap();
        try (var port = new ServerSocket(0)) {
            webPort = port.getLocalPort();
        }
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        registry.add("spring.datasource.url", () -> db);
        registry.add("spring.datasource.username", () -> System.getenv("IT_DB_USERNAME"));
        registry.add("spring.datasource.password", () -> System.getenv("IT_DB_PASSWORD"));
        registry.add("private-space.storage.path", () -> storage.toString());
        registry.add("management.health.diskspace.path", () -> storage.toString());
        registry.add("private-space.allowed-origins", () -> "http://127.0.0.1:" + webPort);
        registry.add("private-space.setup-token", () -> SETUP_TOKEN);
        registry.add("PRIVATE_SPACE_MAIL_ENCRYPTION_KEY", () -> Base64.getEncoder().encodeToString(key));
        registry.add("PRIVATE_SPACE_HME_ENCRYPTION_KEY", () -> HME_KEY);
        registry.add("PRIVATE_SPACE_HME_GENERATOR_URL", () -> "http://127.0.0.1:1");
        registry.add("PRIVATE_SPACE_HME_GENERATOR_TOKEN", () -> SETUP_TOKEN);
    }

    private static void startImap() throws Exception {
        // A dedicated certificate still exercises Angus certificate chain and hostname checks.
        String certificatePassword = UUID.randomUUID().toString();
        Path keyFile = storage.resolve("fixture-imaps.p12");
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process key = new ProcessBuilder(keytool, "-genkeypair", "-alias", "imap-fixture", "-storetype", "PKCS12",
                "-keyalg", "RSA", "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1",
                "-keystore", keyFile.toString(), "-storepass", certificatePassword, "-validity", "2", "-noprompt")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        if (!key.waitFor(20, TimeUnit.SECONDS) || key.exitValue() != 0) throw new IllegalStateException("Test certificate unavailable");
        System.setProperty(DummySSLServerSocketFactory.GREENMAIL_KEYSTORE_FILE_PROPERTY, keyFile.toString());
        System.setProperty(DummySSLServerSocketFactory.GREENMAIL_KEYSTORE_PASSWORD_PROPERTY, certificatePassword);
        var keyStore = new DummySSLServerSocketFactory().getKeyStore();
        var trusted = KeyStore.getInstance("PKCS12");
        trusted.load(null, null);
        trusted.setCertificateEntry("imap-fixture", keyStore.getCertificate("imap-fixture"));
        var managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(trusted);
        var context = SSLContext.getInstance("TLS");
        context.init(null, managers.getTrustManagers(), null);
        trust = context.getSocketFactory();

        first = new GreenMail(new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_IMAPS));
        second = new GreenMail(new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_IMAPS));
        first.start();
        second.start();
    }

    @AfterAll
    static void stopImap() {
        if (first != null) first.stop();
        if (second != null) second.stop();
        System.clearProperty(DummySSLServerSocketFactory.GREENMAIL_KEYSTORE_FILE_PROPERTY);
        System.clearProperty(DummySSLServerSocketFactory.GREENMAIL_KEYSTORE_PASSWORD_PROPERTY);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestImap {
        @Bean
        @Primary
        MailImapGateway fixtureImap() {
            int firstPort = first.getImaps().getPort();
            int secondPort = second.getImaps().getPort();
            return new MailImapGateway(provider -> new MailImapGateway.Endpoint("127.0.0.1",
                    provider.id().equals("qq") ? secondPort : firstPort), trust);
        }
    }

    @Test
    void exercisesRealMailboxAndBrowser() throws Exception {
        var alpha = first.setUser(FIRST, FIRST, SECRET);
        var beta = second.setUser(SECOND, SECOND, SECRET);
        first.setUser(BROWSER_ACCOUNT, BROWSER_ACCOUNT, SECRET);
        var batch = first.setUser(BATCH_ACCOUNT, BATCH_ACCOUNT, SECRET);
        first.setUser("batch-retry@workbench.test", "batch-retry@workbench.test", SECRET);
        first.setUser("batch-third@workbench.test", "batch-third@workbench.test", SECRET);
        first.setUser("batch-fourth@workbench.test", "batch-fourth@workbench.test", SECRET);
        for (int i = 1; i <= 4; i++) {
            String address = "paging-" + i + "@workbench.test";
            first.setUser(address, address, SECRET);
        }
        String lateMailbox = "paging-5@workbench.test";
        var lateArrival = first.setUser(lateMailbox, lateMailbox, SECRET);
        appendFolder("paging-1@workbench.test", "Sent", true,
                message("recipient@workbench.test", "已发送文件夹测试邮件", "验证码 121212", false));
        for (int i = 1; i <= 23; i++) send(batch, BATCH_ACCOUNT, "已有的收件箱邮件 " + i, "历史测试内容", false);
        appendJunk(BATCH_ACCOUNT, "已有的垃圾邮件", "历史垃圾邮件测试内容", true);
        send(alpha, FIRST, "接入前的邮件", "旧验证码 990011", false);
        appendJunk("接入前的垃圾邮件", "旧验证码 991122", true);
        assertThat(call("GET", "/mailbox", null).statusCode()).isEqualTo(401);
        require("POST", "/auth/initialize", Map.of("username", "mailbox-it", "password", WEB_PASSWORD, "setupToken", SETUP_TOKEN), 200);
        JsonNode wrong = require("POST", "/mailbox/accounts", account("gmail", FIRST, "invalid-user-credential"), 422);
        assertThat(wrong.path("code").asString()).isEqualTo("MAIL_AUTH_FAILED");
        assertThat(require("GET", "/mailbox", null, 200).path("accounts").size()).isZero();
        var alphaAccount = require("POST", "/mailbox/accounts", account("gmail", FIRST, SECRET), 201);
        String alphaId = alphaAccount.path("id").asString();
        assertThat(alphaAccount.path("watchSpam").asBoolean()).isTrue();
        assertThat(alphaAccount.path("spamReady").asBoolean()).isTrue();
        var betaAccount = require("POST", "/mailbox/accounts", account("qq", SECOND, SECRET), 201);
        String betaId = betaAccount.path("id").asString();
        assertThat(betaAccount.path("spamError").asString()).isEqualTo("MAIL_SPAM_UNAVAILABLE");
        assertThat(require("GET", "/mailbox", null, 200).toString()).doesNotContain(SECRET, "encryptedCredential", "credentialCipher");
        assertThat(jdbc.queryForList("SELECT HEX(credential) FROM mailbox_account", String.class)).hasSize(2)
                .noneMatch(bytes -> bytes.contains(java.util.HexFormat.of().withUpperCase().formatHex(SECRET.getBytes(StandardCharsets.UTF_8))));

        send(alpha, ALIAS, "双语验证码", "订单号 555555，验证码是 123456。https://example.test/邮件/777777", false);
        send(beta, SECOND, "第二个独立账号", "Your verification code is 234567.", false);
        until(() -> total("") == 2);
        var statusWithArrivals = require("GET", "/mailbox", null, 200);
        var arrivals = statusWithArrivals.path("newArrivals");
        assertThat(arrivals.valueStream().map(item -> item.path("accountId").asString()).toList()).containsExactlyInAnyOrder(alphaId, betaId);
        assertThat(statusWithArrivals.path("latestArrival").path("id").asString()).isEqualTo(arrivals.get(0).path("messageId").asString());
        String betaArrivalId = arrivals.valueStream().filter(item -> betaId.equals(item.path("accountId").asString()))
                .findFirst().orElseThrow().path("messageId").asString();
        require("PUT", "/mailbox/accounts/" + alphaId + "/seen-arrival", Map.of("messageId", betaArrivalId), 204);
        assertThat(require("GET", "/mailbox", null, 200).path("newArrivals").size()).isEqualTo(2);
        var filteredStatus = require("GET", "/mailbox?recipient=" + ALIAS, null, 200);
        assertThat(filteredStatus.path("latestCode").path("code").asString()).isEqualTo("123456");
        assertThat(filteredStatus.path("latestMessage").path("subject").asString()).isEqualTo("双语验证码");
        assertThat(filteredStatus.path("latestArrival").path("id").asString()).isEqualTo(arrivals.get(0).path("messageId").asString());
        assertThat(total(ALIAS)).isEqualTo(1);
        assertThat(total(SECOND)).isEqualTo(1);
        require("POST", "/mailbox/accounts/" + alphaId + "/test", null, 200);
        require("PUT", "/mailbox/accounts/" + alphaId, Map.of("credential", SECRET, "aliases", new String[]{ALIAS}), 200);

        require("PATCH", "/mailbox/accounts/" + alphaId, Map.of("enabled", false), 200);
        send(alpha, FIRST, "暂停期间", "Verification code 345678", false);
        send(beta, SECOND, "未暂停的账号", "Verification code 456789", false);
        until(() -> total(SECOND) == 2);
        assertThat(total(FIRST)).isZero();
        require("PATCH", "/mailbox/accounts/" + alphaId, Map.of("enabled", true), 200);
        until(() -> total(FIRST) == 1);

        require("PUT", "/mailbox/monitor", Map.of("listening", false), 204);
        send(alpha, FIRST, "手动刷新", "中文校验码 567890", false);
        require("POST", "/mailbox/refresh?accountId=" + UUID.randomUUID(), null, 404);
        require("POST", "/mailbox/refresh?accountId=" + alphaId, null, 202);
        until(() -> total(FIRST) == 2);
        assertThat(require("GET", "/mailbox", null, 200).path("listening").asBoolean()).isFalse();
        require("PUT", "/mailbox/monitor", Map.of("listening", true), 204);

        String plainLink = LINK + "&suffix=unchanged.";
        send(alpha, FIRST, "纯文本验证链接", "验证地址\n" + plainLink, false);
        for (int i = 2; i <= 11; i++) send(alpha, FIRST, "分页用邮件 " + i, "分页测试内容", false);
        String verificationLayout = """
                <center><table role="presentation"><tr><td align="center"><table>
                <tr><td><table><tr><td>&nbsp;<br></td></tr></table></td></tr>
                <tr><td align="center">还差最后一步</td></tr>
                <tr><td height="50">&nbsp;</td></tr>
                <tr><td align="center">请完成学生身份验证。</td></tr>
                </table></td></tr></table></center>
                """;
        sendAlternatives(alpha, FIRST, "验证链接测试邮件", "备用纯文本版本\n验证码 654321。", verificationLayout
                        + "<h2>账户验证</h2><p>核对<strong>验证码</strong> 654321。<br>请保留此邮件。</p>"
                        + "<ol><li>输入验证码</li><li>完成验证</li></ol>"
                        + "<table role=\"presentation\"><tr><td><table><tr><th>项目</th><th>状态</th></tr>"
                        + "<tr><td>邮箱</td><td>待验证</td></tr></table></td></tr></table>"
                        + "<table><tr><td>名额</td><td>1</td></tr><tr><td>可用天数</td><td>30</td></tr></table>"
                        + "<img src=\"https://tracking.workbench.invalid/test\" alt=\"验证说明图\">"
                        + "<style>p { color: purple }</style>"
                        + "<a href=\"" + LINK.replace("&", "&amp;") + "\">Verify</a>"
                        + "<a href=\"https://services.sheerid.com.attacker.invalid/verify/not-valid\">忽略</a>"
                        + "<p>" + "long-unbroken-text".repeat(34) + "</p>"
                        + "<p>邮件详情滚动检查。</p>".repeat(40));
        until(() -> total("") == 17);
        JsonNode secondPage = require("GET", "/mailbox/messages?page=2", null, 200);
        assertThat(secondPage.path("items").size()).isEqualTo(7);
        assertThat(secondPage.path("total").asInt()).isEqualTo(17);
        for (JsonNode item : secondPage.path("items")) {
            if ("纯文本验证链接".equals(item.path("subject").asString())) {
                var plainDetail = require("GET", "/mailbox/messages/" + item.path("id").asString(), null, 200);
                assertThat(plainDetail.path("verificationLinks").get(0).asString()).isEqualTo(plainLink);
                assertThat(plainDetail.path("body").asString().lines().findFirst()).contains("验证地址");
                assertThat(plainDetail.path("body").asString().lines().count()).isEqualTo(2);
                assertThat(plainDetail.path("bodyHtml").isNull()).isTrue();
            }
        }
        assertThat(secondPage.path("items").valueStream().map(item -> item.path("subject").asString()).toList())
                .contains("纯文本验证链接");
        var newest = require("GET", "/mailbox?recipient=" + FIRST, null, 200).path("latestCode");
        String messageId = newest.path("id").asString();
        assertThat(newest.path("code").asString()).isEqualTo("654321");
        var detail = require("GET", "/mailbox/messages/" + messageId, null, 200);
        assertThat(detail.path("raw").asString()).contains("text/html", "<table role");
        assertThat(detail.path("body").asString()).contains("备用纯文本版本");
        assertThat(detail.path("bodyHtml").asString())
                .contains("<p>还差最后一步</p>", "<p>请完成学生身份验证。</p>", "<h2>账户验证</h2>", "<strong>验证码</strong>",
                        "<br>", "<ol>", "<table>", "<td>可用天数</td>", "验证说明图")
                .doesNotContain("备用纯文本版本", "tracking.workbench.invalid", "<img", "<center", "&nbsp;", "<style", "href=");
        assertThat(detail.path("verificationLinks").size()).isOne();
        assertThat(detail.path("verificationLinks").get(0).asString()).isEqualTo(LINK);
        assertThat(first.getReceivedMessages()).isNotEmpty().allMatch(mail -> {
            try {
                return !mail.isSet(jakarta.mail.Flags.Flag.SEEN);
            } catch (Exception error) {
                throw new IllegalStateException(error);
            }
        });
        assertThat(call("GET", "/mailbox/messages/" + messageId, null).headers().firstValue("Cache-Control")).contains("no-store");

        second.stop();
        send(alpha, FIRST, "另一账号出错后仍收到", "最近收件测试", false);
        until(() -> total("") == 18 && accountError(betaId));
        require("DELETE", "/mailbox/accounts/" + betaId, null, 204);
        assertThat(total(SECOND)).isEqualTo(2);

        appendJunk("垃圾邮件里的验证码", "验证码 765432", false);
        until(() -> total("") == 19);
        var spam = require("GET", "/mailbox", null, 200).path("latestCode");
        assertThat(spam.path("sourceFolder").asString()).isEqualTo("spam");
        assertThat(spam.path("code").asString()).isEqualTo("765432");
        var spamDetail = require("GET", "/mailbox/messages/" + spam.path("id").asString(), null, 200).path("message");
        assertThat(spamDetail.path("sourceFolder").asString()).isEqualTo("spam");

        verifyAliasPool(alphaId);
        byte[] credential = new MailCredentialCipher(HME_KEY).encrypt(1, alphaId, "icloud-hme", "123", "fixture=unreachable");
        hme.saveConnection(new MailboxHmeConnection(1, FIRST_APPLE, alphaId, "global", "123", "68", credential, "个人", false));
        var secondCredential = new MailCredentialCipher(HME_KEY).encrypt(1, alphaId, "icloud-hme", "124", "fixture=secondary");
        hme.saveConnection(new MailboxHmeConnection(1, SECOND_APPLE, alphaId, "china", "124", "206", secondCredential, "备用", false));
        appleDirectory.save(1, "124", new AppleAddress("directory-active", "directory-secondary@icloud.com", "备用地址", "",
                FIRST, 1796651656036L, "active", false));
        appleDirectory.save(1, "123", new AppleAddress("directory-active", "directory-active@icloud.com", "测试启用地址", "",
                FIRST, 1796651656036L, "active", false));
        appleDirectory.save(1, "123", new AppleAddress("directory-inactive", "directory-inactive@icloud.com", "测试停用地址", "",
                FIRST, 1796651656035L, "inactive", false));
        appleDirectory.save(1, "123", new AppleAddress("directory-inactive-unused", "directory-inactive-unused@icloud.com", "测试未使用地址", "",
                FIRST, 1796651656034L, "inactive", false));
        registerFixtureAlias(alphaId, "directory-inactive@icloud.com");
        assertThat(require("POST", "/mailbox/hide-my-email/pool/mark-used",
                Map.of("addresses", List.of("directory-inactive@icloud.com")), 200).path("marked").asInt()).isOne();
        boolean browserEnabled = "1".equals(System.getenv("IT_MAILBOX_BROWSER"));
        if (browserEnabled) {
            for (int index = 1; index <= 16; index++) {
                registerFixtureAlias(alphaId, "pool-history-" + index + "@private.icloud.com");
            }
            registerFixtureAlias(alphaId, BROWSER_POOL_ALIAS, true);
            registerFixtureAlias(alphaId, "pool-browser-old@private.icloud.com");
            verifyBrowser(lateArrival, lateMailbox, alpha);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mailbox_account WHERE email LIKE 'batch%@workbench.test'",
                    Integer.class)).isEqualTo(4);
            assertThat(total(BATCH_ACCOUNT)).isEqualTo(22);
        }

        int beforeSpamToggle = total("");
        require("PUT", "/mailbox/accounts/" + alphaId, Map.of("watchSpam", false, "aliases", new String[]{ALIAS}), 200);
        appendJunk("未监听时的垃圾邮件", "验证码 778811", false);
        send(alpha, FIRST, "关闭垃圾邮件后仍收到收件箱", "收件箱测试", false);
        until(() -> total("") == beforeSpamToggle + 1);
        require("PUT", "/mailbox/accounts/" + alphaId, Map.of("watchSpam", true, "aliases", new String[]{ALIAS}), 200);
        appendJunk("重新启用后的垃圾邮件", "验证码 889922", false);
        until(() -> total("") == beforeSpamToggle + 2);
        assertThat(require("GET", "/mailbox", null, 200).path("latestCode").path("code").asString()).isEqualTo("889922");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mailbox_message WHERE mailbox_id = ? AND source_folder = 'spam'",
                Integer.class, alphaId)).isEqualTo(2);
        verifyFocusedPolling(alpha, alphaId);
        verifyFolderBackfill(alphaId, browserEnabled);
        verifyIcloudPolling();
        verifyLocalMailboxOperations();
        verifyAliasConsumption();
        verifyAliasBatchProgress();
        verifySheerIdAliasUsage();
        verifyAppleDirectory(alphaId);
        verifyMultipleAppleConnections(alphaId);
        System.out.println("PASS: independent inbox and junk IMAPS polling, default enable, opt-out, resume baseline, and persisted source.");
    }

    private void verifyAppleDirectory(String mailboxId) {
        String root = "/mailbox/hide-my-email";
        String directory = root + "/apple-addresses";
        var active = require("GET", directory + "?filter=active", null, 200).path("items");
        assertThat(active.size()).isOne();
        assertThat(active.get(0).path("id").asString()).isEqualTo("directory-active");
        assertThat(active.get(0).path("createdAt").asLong()).isEqualTo(1796651656036L);
        require("GET", directory + "?filter=unexpected", null, 400);
        require("POST", directory + "/directory-active/delete", null, 409);
        require("POST", directory + "/directory-inactive/deactivate", null, 409);
        require("POST", directory + "/missing/delete", null, 409);
        require("POST", directory + "/sync", null, 502);
        assertThat(require("GET", directory, null, 200).path("total").asInt()).isEqualTo(3);
        var used = require("GET", directory + "?poolUsedOnly=true&filter=inactive&page=2", null, 200);
        assertThat(used.path("total").asInt()).isOne();
        assertThat(used.path("page").asInt()).isOne();
        assertThat(used.path("items").get(0).path("address").asString()).isEqualTo("directory-inactive@icloud.com");
        assertThat(used.path("items").get(0).path("poolUsed").asBoolean()).isTrue();
        assertThat(require("GET", directory + "?poolUsedOnly=true&filter=active", null, 200).path("items").isEmpty()).isTrue();

        String address = "directory-active@icloud.com";
        registerFixtureAlias(mailboxId, address, true);
        int available = require("GET", root, null, 200).path("availableCount").asInt();
        assertThat(hme.availableAddresses(1, List.of(address), null)).containsExactly(address);
        require("POST", directory + "/directory-active/deactivate", null, 502);
        assertThat(require("GET", directory + "?filter=unknown", null, 200).path("items").get(0).path("address").asString())
                .isEqualTo(address);
        assertThat(hme.availableAddresses(1, List.of(address), null)).isEmpty();
        assertThat(hme.addressJob(1, address)).isNotNull();
        assertThat(require("GET", root, null, 200).path("availableCount").asInt()).isEqualTo(available - 1);
        require("POST", root + "/pool/mark-used", Map.of("addresses", List.of(address)), 200);
        assertThat(require("GET", directory + "?poolUsedOnly=true", null, 200).path("total").asInt()).isEqualTo(2);

        var moreUsed = new ArrayList<String>();
        for (int index = 1; index <= 15; index++) {
            String alias = "directory-used-" + index + "@icloud.com";
            appleDirectory.save(1, "123", new AppleAddress("used-" + index, alias, "", "", FIRST,
                    1796651656036L + index, "inactive", false));
            registerFixtureAlias(mailboxId, alias);
            moreUsed.add(alias);
        }
        require("POST", root + "/pool/mark-used", Map.of("addresses", moreUsed), 200);
        var usedPageTwo = require("GET", directory + "?poolUsedOnly=true&filter=inactive&page=2", null, 200);
        assertThat(usedPageTwo.path("total").asInt()).isEqualTo(16);
        assertThat(usedPageTwo.path("page").asInt()).isEqualTo(2);
        assertThat(usedPageTwo.path("items").size()).isOne();
        assertThat(usedPageTwo.path("items").get(0).path("address").asString()).isEqualTo("directory-inactive@icloud.com");
        var searched = require("GET", directory + "?poolUsedOnly=true&filter=inactive&q=%20INACTIVE%40%20", null, 200);
        assertThat(searched.path("total").asInt()).isOne();
        assertThat(searched.path("items").get(0).path("id").asString()).isEqualTo("directory-inactive");
        assertThat(require("GET", directory + "?q=%25", null, 200).path("total").asInt()).isZero();
        System.out.println("PASS: persisted Apple directory, combined pool usage and Apple state pagination, and upstream failure handling.");
    }

    private void verifyAliasPool(String mailboxId) throws Exception {
        String root = "/mailbox/hide-my-email";
        String legacy = "pool-legacy@private.icloud.com";
        String excluded = "pool-not-selected@private.icloud.com";
        String readyOne = "pool-ready-one@private.icloud.com";
        String readyTwo = "pool-ready-two@private.icloud.com";
        registerFixtureAlias(mailboxId, legacy);
        registerFixtureAlias(mailboxId, excluded);
        assertThat(require("GET", root + "?filter=review", null, 200).path("total").asInt()).isEqualTo(2);
        var searched = require("GET", root + "?filter=review&q=%20LEGACY%40%20", null, 200);
        assertThat(searched.path("total").asInt()).isOne();
        assertThat(searched.path("addresses").get(0).path("address").asString()).isEqualTo(legacy);
        assertThat(require("GET", root + "?q=%E4%B8%8D%E5%AD%98%E5%9C%A8", null, 200).path("total").asInt()).isZero();
        require("GET", root + "?q=" + "a".repeat(255), null, 400);
        assertThat(require("GET", root, null, 200).path("availableCount").asInt()).isZero();
        require("POST", root + "/pool/claim", Map.of("requestId", UUID.randomUUID()), 409);
        assertThat(require("POST", root + "/pool/admit", Map.of("addresses", List.of(legacy)), 200)
                .path("added").asInt()).isOne();
        registerFixtureAlias(mailboxId, readyOne, true);
        registerFixtureAlias(mailboxId, readyTwo, true);

        var same = UUID.randomUUID();
        var tokens = List.of(same, same, UUID.randomUUID(), UUID.randomUUID());
        var csrf = require("GET", "/auth/csrf", null, 200).path("token").asString();
        var start = new CyclicBarrier(tokens.size());
        var threads = Executors.newFixedThreadPool(tokens.size());
        try {
            var requests = tokens.stream().map(token -> threads.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return require("POST", root + "/pool/claim", Map.of("requestId", token, "note", "并发领取核对"), 200, csrf);
            })).toList();
            var firstClaim = requests.get(0).get(25, TimeUnit.SECONDS);
            assertThat(requests.get(1).get(25, TimeUnit.SECONDS)).isEqualTo(firstClaim);
            assertThat(List.of(firstClaim.path("address").asString(), requests.get(2).get(25, TimeUnit.SECONDS).path("address").asString(),
                    requests.get(3).get(25, TimeUnit.SECONDS).path("address").asString()))
                    .containsExactlyInAnyOrder(legacy, readyOne, readyTwo);
            assertThat(firstClaim.path("claimNote").asString()).isEqualTo("并发领取核对");
            assertThat(require("POST", root + "/pool/claim", Map.of("requestId", same), 200)).isEqualTo(firstClaim);
        } finally {
            threads.shutdownNow();
        }
        assertThat(require("GET", root + "?filter=claimed", null, 200).path("total").asInt()).isEqualTo(3);
        var review = require("GET", root + "?filter=review", null, 200);
        assertThat(review.path("addresses").get(0).path("address").asString()).isEqualTo(excluded);
        assertThat(review.path("availableCount").asInt()).isZero();
        System.out.println("PASS: concurrent unique claims, idempotent retries, claim history, and opt-in for legacy aliases.");
    }

    private void verifyMultipleAppleConnections(String originalMailbox) {
        String mailbox = "backup-icloud-forwarding@workbench.test";
        String root = "/mailbox/hide-my-email";
        first.setUser(mailbox, mailbox, SECRET);
        String backupMailbox = require("POST", "/mailbox/accounts", account("alibaba", mailbox, SECRET), 201).path("id").asString();
        var cipher = new MailCredentialCipher(HME_KEY);
        byte[] backupCredential = cipher.encrypt(1, backupMailbox, "icloud-hme", "124", "fixture=backup");
        hme.saveConnection(new MailboxHmeConnection(1, SECOND_APPLE, backupMailbox, "china", "124", "206", backupCredential, "备用", false));

        String firstScope = "?connectionId=" + FIRST_APPLE;
        String secondScope = "?connectionId=" + SECOND_APPLE;
        var primary = require("GET", root, null, 200);
        var backup = require("GET", root + secondScope, null, 200);
        assertThat(primary.path("connectionId").asString()).isEqualTo(FIRST_APPLE);
        assertThat(primary.path("connections").size()).isEqualTo(2);
        assertThat(primary.path("mailboxId").asString()).isEqualTo(originalMailbox);
        assertThat(backup.path("connectionId").asString()).isEqualTo(SECOND_APPLE);
        assertThat(backup.path("mailboxId").asString()).isEqualTo(backupMailbox);
        assertThat(backup.path("region").asString()).isEqualTo("china");
        assertThat(backup.path("latestJob").isNull()).isTrue();
        assertThat(backup.path("connections").toString()).doesNotContain("credential", "appleIdentity", "cookie");
        require("GET", root + "?connectionId=" + UUID.randomUUID(), null, 404);

        var aliases = require("GET", root + "/apple-addresses" + secondScope, null, 200).path("items");
        assertThat(aliases.size()).isOne();
        assertThat(aliases.get(0).path("address").asString()).isEqualTo("directory-secondary@icloud.com");
        require("POST", root + "/apple-addresses/directory-inactive/delete" + secondScope, null, 409);
        verifyPoolAccounts(originalMailbox, root);
        require("POST", root + "/jobs" + firstScope, Map.of("label", "主账号批次", "count", 2), 202);
        require("POST", root + "/jobs" + secondScope, Map.of("label", "备用账号批次", "count", 3), 202);
        require("POST", root + "/jobs" + secondScope, Map.of("label", "重复的备用批次", "count", 2), 409);
        assertThat(require("GET", root + firstScope, null, 200).path("latestJob").path("label").asString()).isEqualTo("主账号批次");
        assertThat(require("GET", root + secondScope, null, 200).path("latestJob").path("label").asString()).isEqualTo("备用账号批次");
        assertThat(hme.latest(1, "124").mailboxId()).isEqualTo(backupMailbox);

        assertThat(hme.markNeedsAuth(1, FIRST_APPLE, backupCredential)).isZero();
        assertThat(hme.markNeedsAuth(1, SECOND_APPLE, backupCredential)).isOne();
        assertThat(require("GET", root + firstScope, null, 200).path("needsAuth").asBoolean()).isFalse();
        assertThat(require("GET", root + secondScope, null, 200).path("needsAuth").asBoolean()).isTrue();
        System.out.println("PASS: independent Apple connections, directories, receiving mailboxes, generation jobs, and authorization state.");
    }

    private void verifyPoolAccounts(String mailbox, String root) {
        String first = "account-first@icloud.com";
        String second = "account-second@icloud.com";
        // Identical forwarding destinations and a later binding change must not affect ownership.
        registerFixtureAlias(mailbox, first, true, "123");
        registerFixtureAlias(mailbox, second, true, "124");
        var primary = require("GET", root + "?poolAccountId=" + FIRST_APPLE + "&filter=available&q=account-", null, 200);
        assertThat(primary.path("total").asInt()).isOne();
        assertThat(primary.path("addresses").get(0).path("poolAccountId").asString()).isEqualTo(FIRST_APPLE);
        assertThat(primary.path("historicalAccountIds").size()).isOne();
        String legacy = primary.path("historicalAccountIds").get(0).asString();
        assertThat(require("GET", root + "?poolAccountId=" + legacy, null, 200).path("total").asInt()).isPositive();
        var backup = require("GET", root + "?poolAccountId=" + SECOND_APPLE, null, 200);
        assertThat(backup.path("availableCount").asInt()).isOne();
        assertThat(call("GET", root + "/pool/export?poolAccountId=" + SECOND_APPLE, null).body().strip()).isEqualTo(second);
        String export = root + "/pool/export-and-mark";
        String id = UUID.randomUUID().toString();
        var selected = Map.of("requestId", id, "poolAccountId", SECOND_APPLE, "addresses", List.of(first, second));
        assertThat(call("POST", export, selected).body().strip()).isEqualTo(second);
        assertThat(call("POST", export, selected).body().strip()).isEqualTo(second);
        require("POST", export, Map.of("requestId", id, "poolAccountId", FIRST_APPLE, "addresses", List.of(first, second)), 409);
        assertThat(call("GET", root + "/pool/export?poolAccountId=" + FIRST_APPLE, null).body().lines().toList())
                .contains(first).doesNotContain(second);
        String claim = root + "/pool/claim";
        String request = UUID.randomUUID().toString();
        require("POST", claim, Map.of("requestId", request, "poolAccountId", SECOND_APPLE), 409);
        assertThat(require("POST", claim, Map.of("requestId", request, "poolAccountId", FIRST_APPLE), 200)
                .path("poolAccountId").asString()).isEqualTo(FIRST_APPLE);
        require("POST", claim, Map.of("requestId", request, "poolAccountId", SECOND_APPLE), 409);
        String copied = "account-copied@icloud.com";
        registerFixtureAlias(mailbox, copied, true, "124");
        var wrongScope = Map.of("addresses", List.of(copied), "poolAccountId", FIRST_APPLE);
        assertThat(require("POST", root + "/pool/available/mark-used", wrongScope, 200).path("marked").asInt()).isZero();
        var all = Map.of("requestId", UUID.randomUUID().toString(), "poolAccountId", SECOND_APPLE);
        assertThat(call("POST", export, all).body().strip()).isEqualTo(copied);
        String local = "remove-local@icloud.com";
        registerFixtureAlias(mailbox, local, true, "124");
        String remove = root + "/pool/remove";
        assertThat(require("POST", remove, Map.of("addresses", List.of(local), "poolAccountId", FIRST_APPLE), 200)
                .path("removed").asInt()).isZero();
        var removal = Map.of("addresses", List.of(local, copied, first), "poolAccountId", SECOND_APPLE);
        assertThat(require("POST", remove, removal, 200).path("removed").asInt()).isEqualTo(2);
        assertThat(require("POST", remove, removal, 200).path("removed").asInt()).isZero();
        assertThat(require("GET", root + "?q=remove-local", null, 200).path("total").asInt()).isZero();
        assertThat(require("GET", root + "?q=account-first", null, 200).path("total").asInt()).isOne();
        assertThat(hme.availableAddresses(1, List.of(local), null)).isEmpty();
        assertThat(hme.addressJob(1, local)).isNotNull();
        require("POST", root + "/apple-addresses/directory-inactive/delete?connectionId=" + FIRST_APPLE
                + "&removeFromPool=true", null, 502);
        assertThat(require("GET", root + "?q=directory-inactive%40", null, 200).path("total").asInt()).isOne();
        String deleted = "remote-deleted@icloud.com";
        registerFixtureAlias(mailbox, deleted, true, "124");
        appleDirectory.save(1, "124", new AppleAddress("removed", deleted, "", "", FIRST, 1L, "inactive", false));
        assertThat(hme.removeDeletedAppleAddress(1, "124", "removed")).isZero();
        appleDirectory.changeState(1, "124", "removed", "inactive", "deleted");
        assertThat(hme.removeDeletedAppleAddress(1, "123", "removed")).isZero();
        assertThat(hme.removeDeletedAppleAddress(1, "124", "removed")).isOne();
        assertThat(require("GET", root + "?q=remote-deleted", null, 200).path("total").asInt()).isZero();
        System.out.println("PASS: local removal, account isolation, upstream failure and deleted-snapshot cleanup.");
        System.out.println("PASS: scoped ownership, historical aliases, copy, export, claim and retry isolation.");
    }

    private void verifyAliasConsumption() throws Exception {
        String mailbox = "pool-receipts@workbench.test";
        String alias = "pool-receipt-test@private.icloud.com";
        String pool = "/mailbox/hide-my-email";
        first.setUser(mailbox, mailbox, SECRET);
        appendFolder(mailbox, "Sent", true, message(mailbox, "已发送文件夹准备", "测试内容", false));
        appendFolder(mailbox, "Archive", true, message(mailbox, "归档文件夹准备", "测试内容", false));
        String id = require("POST", "/mailbox/accounts", Map.of("provider", "alibaba", "email", mailbox,
                "credential", SECRET, "includeHistory", true, "syncAllFolders", true), 201).path("id").asString();
        registerFixtureAlias(id, alias, true);

        UUID requestId = UUID.randomUUID();
        var claim = require("POST", pool + "/pool/claim", Map.of("requestId", requestId), 200);
        if (!alias.equals(claim.path("address").asString())) {
            // The browser test leaves one other approved test address in the pool.
            requestId = UUID.randomUUID();
            claim = require("POST", pool + "/pool/claim", Map.of("requestId", requestId), 200);
        }
        assertThat(claim.path("address").asString()).isEqualTo(alias);
        assertThat(claim.path("poolState").asString()).isEqualTo("claimed");
        assertThat(claim.path("consumedAt").isNull()).isTrue();
        var claimedAt = java.time.Instant.parse(claim.path("claimedAt").asString());

        var old = message(alias, "领取前的来信", "旧信", false);
        old.setSentDate(java.util.Date.from(claimedAt.minusSeconds(120)));
        appendFolder(mailbox, "INBOX", false, old);
        until(() -> total(alias) == 1);
        assertThat(require("POST", pool + "/pool/claim", Map.of("requestId", requestId), 200)
                .path("poolState").asString()).isEqualTo("claimed");
        until(() -> java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).isAfter(claimedAt));
        var sent = message(alias, "发给匿名地址的已发送副本", "仅有收件人", false);
        sent.removeHeader("Delivered-To");
        appendFolder(mailbox, "Sent", false, sent);
        until(() -> total(alias) == 2);
        assertThat(require("POST", pool + "/pool/claim", Map.of("requestId", requestId), 200)
                .path("poolState").asString()).isEqualTo("claimed");

        var forwarded = message(mailbox, "匿名地址的新来信", "已转发的真实 IMAP 测试邮件", false);
        forwarded.setHeader("X-Original-To", alias);
        int availableBeforeReceipt = require("GET", pool, null, 200).path("availableCount").asInt();
        appendFolder(mailbox, "Archive", false, forwarded);
        until(() -> require("GET", pool + "?filter=consumed", null, 200).path("addresses").valueStream()
                .anyMatch(item -> alias.equals(item.path("address").asString())));
        var consumed = require("POST", pool + "/pool/claim", Map.of("requestId", requestId), 200);
        assertThat(consumed.path("poolState").asString()).isEqualTo("consumed");
        assertThat(java.time.Instant.parse(consumed.path("consumedAt").asString())).isAfter(claimedAt);
        assertThat(require("GET", pool, null, 200).path("availableCount").asInt()).isEqualTo(availableBeforeReceipt);

        require("DELETE", "/mailbox/accounts/" + id + "/messages", null, 204);
        assertThat(total(alias)).isZero();
        assertThat(require("POST", pool + "/pool/claim", Map.of("requestId", requestId), 200)).isEqualTo(consumed);
        System.out.println("PASS: IMAP delivery alone consumes a claim after its timestamp, and removal of the mail preserves consumption.");
    }

    private void verifySheerIdAliasUsage() throws Exception {
        String mailbox = "sheerid-usage@workbench.test";
        String historyAlias = "sheerid-history@private.icloud.com";
        String newAlias = "sheerid-new@private.icloud.com";
        String sentAlias = "sheerid-sent@private.icloud.com";
        String manualAlias = "sheerid-manual@private.icloud.com";
        String pool = "/mailbox/hide-my-email";
        first.setUser(mailbox, mailbox, SECRET);

        var archived = message(mailbox, "归档中的 SheerID 来信", "原始收件人见投递头", false);
        archived.setFrom(new InternetAddress("Verify@SheerID.com", "SheerID Verification"));
        archived.setHeader("X-Original-To", historyAlias);
        appendFolder(mailbox, "Archive", true, archived);
        var sent = message(sentAlias, "已发送的副本", "只有 To 头", false);
        sent.setFrom(new InternetAddress("verify@sheerid.com"));
        sent.removeHeader("Delivered-To");
        appendFolder(mailbox, "Sent", true, sent);
        String id = require("POST", "/mailbox/accounts", Map.of("provider", "alibaba", "email", mailbox,
                "credential", SECRET, "includeHistory", true, "syncAllFolders", true), 201).path("id").asString();
        until(() -> total(historyAlias) == 1 && total(sentAlias) == 1);
        registerFixtureAlias(id, historyAlias, true);
        registerFixtureAlias(id, sentAlias);
        registerFixtureAlias(id, manualAlias, true);
        registerFixtureAlias(id, newAlias, true);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version = '53' AND success", Integer.class)).isOne();
        try (var connection = jdbc.getDataSource().getConnection()) {
            V53__backfill_sheerid_alias_usage.backfill(connection);
        }
        assertThat(hme.countAddresses(1, "review", "", null)).isPositive();
        assertThat(jdbc.queryForObject("SELECT consumption_source FROM mailbox_hme_address WHERE address = ?",
                String.class, historyAlias)).isEqualTo("sheerid");
        assertThat(jdbc.queryForObject("SELECT consumed_at FROM mailbox_hme_address WHERE address = ?",
                LocalDateTime.class, sentAlias)).isNull();

        int availableBefore = hme.countAvailable(1, null);
        var spoof = message(newAlias, "相似域名的邮件", "测试内容", false);
        spoof.setFrom(new InternetAddress("verify@sheerid.com.example.test", "SheerID Verification"));
        appendFolder(mailbox, "INBOX", false, spoof);
        until(() -> total(newAlias) == 1);
        assertThat(hme.countAvailable(1, null)).isEqualTo(availableBefore);
        var incoming = message(newAlias, "新的 SheerID 来信", "测试内容", false);
        incoming.setFrom(new InternetAddress("verify@sheerid.com"));
        appendFolder(mailbox, "INBOX", false, incoming);
        until(() -> hme.countAvailable(1, null) == availableBefore - 1);
        assertThat(require("GET", pool + "?filter=consumed", null, 200).path("addresses").valueStream()
                .filter(item -> newAlias.equals(item.path("address").asString())).findFirst()).hasValueSatisfying(item -> {
                    assertThat(item.path("consumptionSource").asString()).isEqualTo("sheerid");
                    assertThat(item.path("claimedAt").isNull()).isTrue();
                });

        var selected = Map.of("addresses", List.of(manualAlias, sentAlias, historyAlias, manualAlias.toUpperCase(java.util.Locale.ROOT)));
        assertThat(require("POST", pool + "/pool/mark-used", selected, 200).path("marked").asInt()).isEqualTo(2);
        assertThat(require("POST", pool + "/pool/mark-used", selected, 200).path("marked").asInt()).isZero();
        assertThat(require("POST", pool + "/pool/admit", Map.of("addresses", List.of(sentAlias)), 200).path("added").asInt()).isZero();
        assertThat(hme.countAvailable(1, null)).isEqualTo(availableBefore - 2);
        assertThat(jdbc.queryForList("SELECT consumption_source FROM mailbox_hme_address WHERE address IN (?, ?) ORDER BY address",
                String.class, manualAlias, sentAlias)).containsExactly("manual", "manual");
        assertThat(total(historyAlias)).isOne();
        System.out.println("PASS: existing and new SheerID mail, exact sender domain, delivery evidence, and idempotent manual marking.");

        var available = new java.util.ArrayList<String>();
        for (int index = 0; index < 16; index++) {
            String address = "export-ready-" + index + "@private.icloud.com";
            registerFixtureAlias(id, address, true);
            available.add(address);
        }
        String export = pool + "/pool/export";
        int availableCount = hme.countAvailable(1, null);
        var all = call("GET", export, null);
        assertThat(all.statusCode()).isEqualTo(200);
        assertThat(all.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(all.headers().firstValue("Content-Disposition")).hasValueSatisfying(value ->
                assertThat(value).startsWith("attachment").contains("icloud-available-addresses.txt"));
        assertThat(all.body().lines().toList()).hasSize(availableCount)
                .containsAll(available).doesNotContain(newAlias, historyAlias, manualAlias, sentAlias);
        String exportAndMark = pool + "/pool/export-and-mark";
        String requestId = UUID.randomUUID().toString();
        var exportSelection = Map.of("requestId", requestId,
                "addresses", List.of(available.get(0), manualAlias, available.get(15), available.get(0)));
        var selectedExport = call("POST", exportAndMark, exportSelection);
        assertThat(selectedExport.statusCode()).isEqualTo(200);
        assertThat(selectedExport.body().lines().toList()).containsExactlyInAnyOrder(available.get(0), available.get(15));
        assertThat(hme.countAvailable(1, null)).isEqualTo(availableCount - 2);
        assertThat(call("POST", exportAndMark, exportSelection).body()).isEqualTo(selectedExport.body());
        require("POST", exportAndMark, Map.of("requestId", requestId), 409);
        require("POST", exportAndMark, Map.of("requestId", UUID.randomUUID().toString(), "addresses", List.of()), 400);

        String markCopied = pool + "/pool/available/mark-used";
        var copySelection = Map.of("addresses", List.of(available.get(2), available.get(0), manualAlias));
        assertThat(require("POST", markCopied, copySelection, 200).path("marked").asInt()).isOne();
        assertThat(require("POST", markCopied, copySelection, 200).path("marked").asInt()).isZero();
        assertThat(hme.countAvailable(1, null)).isEqualTo(availableCount - 3);

        String remaining = call("GET", export, null).body();
        var allExport = call("POST", exportAndMark, Map.of("requestId", UUID.randomUUID().toString()));
        assertThat(allExport.statusCode()).isEqualTo(200);
        assertThat(allExport.body()).isEqualTo(remaining);
        assertThat(hme.countAvailable(1, null)).isZero();
        System.out.println("PASS: read-only address copy, confirmed copy marking, atomic full/selected TXT export, and replay of exported receipts.");
    }

    private void verifyAliasBatchProgress() {
        String root = "/mailbox/hide-my-email";
        String label = "批量生成验收";
        require("POST", root + "/jobs", Map.of("label", label, "count", 51), 400);
        require("POST", root + "/jobs", Map.of("label", label, "count", 50), 202);
        String id = jdbc.queryForObject("SELECT id FROM mailbox_hme_job WHERE label = ? AND requested_count = 50", String.class, label);
        String token = UUID.randomUUID().toString();
        String lease = "UPDATE mailbox_hme_job SET created_at=UTC_TIMESTAMP(6), lease_token=?, lease_until=UTC_TIMESTAMP(6)+INTERVAL 90 SECOND WHERE id=?";
        assertThat(jdbc.update(lease, token, id)).isOne();
        assertThat(MailboxHmeServiceImpl.rateLimitDelaySeconds(0, 10)).isEqualTo(30);
        assertThat(MailboxHmeServiceImpl.rateLimitDelaySeconds(0, 0)).isEqualTo(1800);
        assertThat(MailboxHmeServiceImpl.rateLimitDelaySeconds(120, 60)).isEqualTo(240);
        assertThat(MailboxHmeServiceImpl.rateLimitDelaySeconds(14_400, 100_000)).isEqualTo(100_000);
        hme.deferRateLimited(id, token, 120);
        var waiting = require("GET", root, null, 200).path("latestJob");
        assertThat(waiting.path("state").asString()).isEqualTo("waiting");
        assertThat(waiting.path("error").asString()).isEqualTo("rate_limited");
        assertThat(java.time.Instant.parse(waiting.path("nextAttemptAt").asString())).isAfter(java.time.Instant.now().plusSeconds(90));
        assertThat(hme.latest(1, "123").rateLimitDelaySeconds()).isEqualTo(120);

        String alias = "batch-progress@private.icloud.com";
        int availableBeforeSave = require("GET", root, null, 200).path("availableCount").asInt();
        transactions.executeWithoutResult(status -> {
            assertThat(jdbc.update(lease, token, id)).isOne();
            assertThat(jdbc.update("UPDATE mailbox_hme_job SET candidate=?, reserve_started=TRUE WHERE id=?", alias, id)).isOne();
            hme.insertAddress(hme.lockClaim(id, token));
            hme.completeAddress(id, token);
        });
        var progress = require("GET", root, null, 200);
        assertThat(progress.path("latestJob").path("completedCount").asInt()).isOne();
        assertThat(progress.path("availableCount").asInt()).isEqualTo(availableBeforeSave + 1);
        assertThat(hme.latest(1, "123").rateLimitDelaySeconds()).isZero();

        String cancel = root + "/jobs/" + id + "/cancel-retry";
        assertThat(jdbc.update(lease, token, id)).isOne();
        hme.deferRateLimited(id, token, 120);
        require("POST", root + "/jobs/" + UUID.randomUUID() + "/cancel-retry", null, 409);
        assertThat(jdbc.update(lease, token, id)).isOne();
        require("POST", cancel, null, 409);
        hme.deferRateLimited(id, token, 120);
        require("POST", cancel, null, 204);
        require("POST", root + "/jobs/retry", null, 409);
        var cancelled = require("GET", root, null, 200);
        assertThat(cancelled.path("latestJob").path("state").asString()).isEqualTo("cancelled");
        assertThat(cancelled.path("latestJob").path("completedCount").asInt()).isOne();
        assertThat(hme.addressJob(1, alias)).isEqualTo(id);
        assertThat(cancelled.path("availableCount").asInt()).isEqualTo(availableBeforeSave + 1);
        jdbc.update("UPDATE mailbox_hme_job SET next_attempt_at = UTC_TIMESTAMP(6) - INTERVAL 1 SECOND WHERE id = ?", id);
        assertThat(hme.claim(id, token)).isZero();
        System.out.println("PASS: 50-address queue, persisted rate-limit schedule, cancellation, and retention of saved addresses.");
    }

    private void verifyLocalMailboxOperations() throws Exception {
        String target = "local-operations@workbench.test";
        String neighbor = "local-operations-neighbor@workbench.test";
        var targetUser = first.setUser(target, target, SECRET);
        var neighborUser = first.setUser(neighbor, neighbor, SECRET);
        var inboxHistory = message(target, "较早收件箱邮件", "第一封", false);
        var latestInSent = message(target, "最新一封来自已发送", "第二封", false);
        var higherUid = message(target, "UID 较大但更早", "第三封", false);
        var now = java.time.Instant.now();
        inboxHistory.setSentDate(java.util.Date.from(now.minusSeconds(300)));
        latestInSent.setSentDate(java.util.Date.from(now.minusSeconds(100)));
        higherUid.setSentDate(java.util.Date.from(now.minusSeconds(200)));
        appendFolder(target, "INBOX", false, inboxHistory);
        appendFolder(target, "Sent", true, latestInSent, higherUid);
        String id = require("POST", "/mailbox/accounts", Map.of("provider", "alibaba", "email", target,
                "credential", SECRET, "includeHistory", true, "syncAllFolders", true), 201).path("id").asString();
        String neighborId = require("POST", "/mailbox/accounts", account("alibaba", neighbor, SECRET), 201).path("id").asString();
        send(neighborUser, neighbor, "其他邮箱历史", "保留这封", false);
        String account = "/mailbox/accounts/" + id;
        String history = "/mailbox/messages?accountId=" + id;
        until(() -> total(target) == 3 && total(neighbor) == 1);

        JsonNode targetItems = require("GET", history, null, 200).path("items");
        List<String> selected = targetItems.valueStream()
                .filter(item -> !"最新一封来自已发送".equals(item.path("subject").asString()))
                .map(item -> item.path("id").asString()).toList();
        assertThat(selected).hasSize(2);
        require("POST", "/mailbox/messages/batch-delete", Map.of("ids", List.of(selected.get(0), "-1")), 400);
        assertThat(total(target)).isEqualTo(3);
        var ids = List.of(selected.get(0), selected.get(1), selected.get(0));
        assertThat(require("POST", "/mailbox/messages/batch-delete", Map.of("ids", ids), 200)
                .path("deleted").asInt()).isEqualTo(2);
        assertThat(require("POST", "/mailbox/messages/batch-delete", Map.of("ids", ids), 200)
                .path("deleted").asInt()).isZero();
        require("GET", "/mailbox/messages/" + selected.get(0), null, 404);
        assertThat(total(target)).isEqualTo(1);
        assertThat(total(neighbor)).isEqualTo(1);
        assertThat(require("GET", history, null, 200).path("items").get(0).path("subject").asString())
                .isEqualTo("最新一封来自已发送");

        require("DELETE", account + "/messages", null, 204);
        assertThat(total(target)).isZero();
        assertThat(total(neighbor)).isEqualTo(1);
        try (var store = folderFixtureStore(target)) {
            Folder inbox = store.getFolder("INBOX");
            Folder sent = store.getFolder("Sent");
            inbox.open(Folder.READ_ONLY);
            assertThat(inbox.getMessageCount()).isEqualTo(1);
            inbox.close(false);
            sent.open(Folder.READ_ONLY);
            assertThat(sent.getMessageCount()).isEqualTo(2);
            sent.close(false);
        }

        require("POST", account + "/backfill/latest", null, 202);
        until(() -> mailboxAccount(id).path("backfillState").asString().equals("complete"));
        assertThat(mailboxAccount(id).path("enabled").asBoolean()).isFalse();
        var latestOnly = require("GET", history, null, 200);
        assertThat(latestOnly.path("total").asInt()).isEqualTo(1);
        assertThat(latestOnly.path("items").get(0).path("subject").asString()).isEqualTo("最新一封来自已发送");
        assertThat(latestOnly.path("items").get(0).path("remoteFolder").asString()).isEqualTo("Sent");
        require("POST", account + "/backfill/latest", null, 202);
        until(() -> mailboxAccount(id).path("backfillState").asString().equals("complete"));
        assertThat(total(target)).isEqualTo(1);

        require("DELETE", account + "/messages", null, 204);
        require("PATCH", account, Map.of("enabled", true), 200);
        send(targetUser, target, "清空后新邮件", "清空后正常监听", false);
        until(() -> total(target) == 1);
        assertThat(require("GET", history, null, 200).path("items").get(0).path("subject").asString()).isEqualTo("清空后新邮件");

        require("POST", "/mailbox/accounts/batch-remove",
                Map.of("ids", List.of(id, UUID.randomUUID().toString()), "deleteHistory", true), 404);
        assertThat(mailboxAccount(id).path("id").asString()).isEqualTo(id);
        assertThat(total(target)).isEqualTo(1);
        require("POST", "/mailbox/accounts/batch-remove", Map.of("ids", List.of(id, neighborId)), 204);
        assertThat(require("GET", "/mailbox", null, 200).path("accounts").valueStream().map(item -> item.path("id").asString()).toList())
                .doesNotContain(id, neighborId);
        assertThat(total(target)).isEqualTo(1);
        assertThat(total(neighbor)).isEqualTo(1);

        String readdedId = require("POST", "/mailbox/accounts", account("alibaba", target, SECRET), 201).path("id").asString();
        send(targetUser, target, "此次接入后的邮件", "验证码 818281", false);
        until(() -> total(target) == 2);
        String readdedMessage = require("GET", "/mailbox/messages?accountId=" + readdedId, null, 200)
                .path("items").get(0).path("id").asString();
        require("DELETE", "/mailbox/accounts/" + readdedId + "?deleteHistory=true", null, 204);
        require("GET", "/mailbox/messages/" + readdedMessage, null, 404);
        assertThat(total(target)).isEqualTo(1);
        assertThat(total(neighbor)).isEqualTo(1);
        try (var store = folderFixtureStore(target)) {
            Folder inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_ONLY);
            assertThat(inbox.getMessageCount()).isEqualTo(3);
            inbox.close(false);
        }
        System.out.println("PASS: local-only cleanup and removal, rollback for missing accounts, default retention, and unchanged IMAP mail.");
    }

    private void verifyIcloudPolling() throws Exception {
        verifyIcloudAccount("workbench-local-part@icloud.com", "workbench-local-part");
        verifyIcloudAccount("workbench-full-address@icloud.com", "workbench-full-address@icloud.com");
        System.out.println("PASS: iCloud mailbox name and full-address fallback over TLS, saved credentials, and inbox sync.");
    }

    private void verifyIcloudAccount(String address, String login) throws Exception {
        String appPassword = "aaaa-bbbb-cccc-dddd";
        var inbox = first.setUser(address, login, appPassword);
        send(inbox, address, "iCloud 验证码", "验证码 649815", false);
        var added = require("POST", "/mailbox/accounts", Map.of("provider", "icloud", "email", address,
                "credential", appPassword, "includeHistory", true, "syncAllFolders", false, "watchSpam", false), 201);
        String id = added.path("id").asString();
        assertThat(added.path("provider").asString()).isEqualTo("icloud");
        assertThat(added.path("email").asString()).isEqualTo(address);
        require("POST", "/mailbox/accounts/" + id + "/test", null, 200);
        require("POST", "/mailbox/refresh", null, 202);
        until(() -> total(address) == 1);
        assertThat(require("GET", "/mailbox?accountId=" + id, null, 200)
                .path("latestCode").path("code").asString()).isEqualTo("649815");

        if (login.equals(address)) {
            String alias = "workbench-forwarded-fixture@private.icloud.com";
            registerFixtureAlias(id, alias);
            var forwarded = message(alias, "iCloud 别名转发", "验证码 619873", false);
            forwarded.setHeader("Delivered-To", address);
            inbox.deliver(forwarded);
            require("POST", "/mailbox/refresh", null, 202);
            until(() -> total(alias) == 1);
            var latest = require("GET", "/mailbox?accountId=" + id, null, 200).path("latestCode");
            assertThat(latest.path("recipient").asString()).isEqualTo(alias);
            assertThat(latest.path("hiddenRecipient").asString()).isEqualTo(alias);
            assertThat(latest.path("code").asString()).isEqualTo("619873");
        }
    }

    private void verifyFolderBackfill(String alphaId, boolean deletedAliasReceipt) throws Exception {
        for (String path : List.of("Sent", "Drafts", "Trash", "Projects")) {
            appendFolder(FIRST, path, true, message(ALIAS, "历史 " + path, "验证码 898989", false));
        }
        Message[] history = new Message[183];
        for (int index = 0; index < history.length; index++) {
            history[index] = message(ALIAS, "归档历史 " + index, "归档内容", false);
        }
        appendFolder(FIRST, "Projects/Archive", true, history);
        String accountHistory = "/mailbox/messages?accountId=" + alphaId;
        String archive = accountHistory + "&folder=Projects%2FArchive";
        String aliasHistory = accountHistory + "&recipient=" + BROWSER_POOL_ALIAS;
        int previousTotal = require("GET", accountHistory, null, 200).path("total").asInt();
        assertThat(require("GET", archive, null, 200).path("total").asInt()).isZero();
        assertThat(require("GET", aliasHistory, null, 200).path("total").asInt()).isZero();
        require("POST", "/mailbox/accounts/" + UUID.randomUUID() + "/backfill", null, 404);
        require("POST", "/mailbox/accounts/" + alphaId + "/backfill", null, 202);
        assertThat(require("GET", "/mailbox", null, 200).path("listening").asBoolean()).isFalse();
        until(() -> jdbc.queryForObject("SELECT COUNT(*) FROM mailbox_backfill_folder WHERE mailbox_id = ?", Integer.class, alphaId) > 0);
        assertThat(mailboxAccount(alphaId).path("backfillState").asString()).isEqualTo("running");
        require("PATCH", "/mailbox/accounts/" + alphaId, Map.of("enabled", true), 409);
        appendFolder(FIRST, "Projects/Archive", false, message(ALIAS, "补收开始后的来信", "增量内容", false));
        require("POST", "/mailbox/accounts/" + alphaId + "/backfill", null, 202);
        until(() -> mailboxAccount(alphaId).path("backfillState").asString().equals("complete"));
        assertThat(mailboxAccount(alphaId).path("enabled").asBoolean()).isFalse();
        assertThat(require("GET", archive, null, 200).path("total").asInt()).isEqualTo(history.length);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mailbox_message WHERE mailbox_id = ? AND remote_folder = ? AND new_arrival",
                Integer.class, alphaId, "Projects/Archive")).isZero();
        int restoredAliasReceipts = deletedAliasReceipt ? 1 : 0;
        assertThat(require("GET", aliasHistory, null, 200).path("total").asInt()).isEqualTo(restoredAliasReceipts);
        assertThat(require("GET", accountHistory, null, 200).path("total").asInt())
                .isEqualTo(previousTotal + history.length + 7 + restoredAliasReceipts);
        var status = require("GET", "/mailbox?accountId=" + alphaId, null, 200);
        assertThat(status.path("folders").valueStream().map(folder -> folder.path("path").asString()).toList())
                .contains("INBOX", "Junk", "Sent", "Drafts", "Trash", "Projects", "Projects/Archive");
        assertThat(status.path("latestCode").path("code").asString()).isNotEqualTo("898989");
        var item = require("GET", archive, null, 200).path("items").get(0);
        assertThat(item.path("sourceFolder").asString()).isEqualTo("other");
        assertThat(require("GET", "/mailbox/messages/" + item.path("id").asString(), null, 200)
                .path("message").path("remoteFolder").asString()).isEqualTo("Projects/Archive");

        String otherAddress = "backfill-neighbor@workbench.test";
        var other = first.setUser(otherAddress, otherAddress, SECRET);
        require("POST", "/mailbox/accounts", account("alibaba", otherAddress, SECRET), 201);
        require("PUT", "/mailbox/monitor", Map.of("listening", true), 204);
        send(other, otherAddress, "其他账号继续监听", "监听状态测试", false);
        require("POST", "/mailbox/refresh", null, 202);
        until(() -> total(otherAddress) == 1);
        assertThat(require("GET", archive, null, 200).path("total").asInt()).isEqualTo(history.length);
        require("PATCH", "/mailbox/accounts/" + alphaId, Map.of("enabled", true), 200);
        until(() -> require("GET", archive, null, 200).path("total").asInt() == history.length + 1);
        require("POST", "/mailbox/accounts/" + alphaId + "/backfill", null, 202);
        until(() -> mailboxAccount(alphaId).path("backfillState").asString().equals("complete"));
        assertThat(mailboxAccount(alphaId).path("enabled").asBoolean()).isFalse();
        assertThat(require("GET", archive, null, 200).path("total").asInt()).isEqualTo(history.length + 1);
        assertThat(require("GET", "/mailbox", null, 200).path("listening").asBoolean()).isTrue();
        try (var store = folderFixtureStore(FIRST)) {
            Folder remote = store.getFolder("Projects/Archive");
            remote.open(Folder.READ_ONLY);
            for (Message mail : remote.getMessages()) assertThat(mail.isSet(jakarta.mail.Flags.Flag.SEEN)).isFalse();
            remote.close(false);
        }
        System.out.println("PASS: independent one-time backfill, fixed folder boundaries, auto-stop, isolated listening, deduplication, and read-only fetch.");
    }

    private JsonNode mailboxAccount(String id) {
        return require("GET", "/mailbox", null, 200).path("accounts").valueStream()
                .filter(account -> id.equals(account.path("id").asString())).findFirst().orElseThrow();
    }

    private void verifyFocusedPolling(GreenMailUser alpha, String alphaId) throws Exception {
        String otherAddress = "other-focus@workbench.test";
        var other = first.setUser(otherAddress, otherAddress, SECRET);
        String otherId = require("POST", "/mailbox/accounts", account("alibaba", otherAddress, SECRET), 201).path("id").asString();
        String alphaAliasHistory = "/mailbox/messages?accountId=" + alphaId + "&recipient=" + ALIAS;
        String otherHistory = "/mailbox/messages?accountId=" + otherId;

        require("PATCH", "/mailbox/accounts/" + alphaId, Map.of("enabled", false), 200);
        require("PUT", "/mailbox/monitor", Map.of("listening", true, "accountId", alphaId), 204);
        require("PUT", "/mailbox/monitor", Map.of("listening", true, "accountId", UUID.randomUUID().toString()), 404);
        assertThat(require("GET", "/mailbox", null, 200).path("focusedAccountId").asString()).isEqualTo(alphaId);
        var otherChecked = jdbc.queryForObject("SELECT last_checked_at FROM mailbox_account WHERE id = ?", LocalDateTime.class, otherId);

        send(other, ALIAS, "非监听账号邮件", "验证码 345601", false);
        send(alpha, ALIAS, "仅监听账号邮件", "验证码 345602", false);
        until(() -> require("GET", alphaAliasHistory, null, 200).path("total").asInt() == 2);
        assertThat(require("GET", otherHistory, null, 200).path("total").asInt()).isZero();

        require("PUT", "/mailbox/monitor", Map.of("listening", false), 204);
        var stopped = require("GET", "/mailbox", null, 200);
        assertThat(stopped.path("listening").asBoolean()).isFalse();
        assertThat(stopped.path("focusedAccountId").asString()).isEqualTo(alphaId);
        send(alpha, ALIAS, "单邮箱手动刷新", "验证码 345603", false);
        require("POST", "/mailbox/refresh", null, 202);
        until(() -> require("GET", alphaAliasHistory, null, 200).path("total").asInt() == 3);
        assertThat(jdbc.queryForObject("SELECT last_checked_at FROM mailbox_account WHERE id = ?", LocalDateTime.class, otherId)).isEqualTo(otherChecked);
        assertThat(require("GET", otherHistory, null, 200).path("total").asInt()).isZero();

        require("PUT", "/mailbox/monitor", Map.of("listening", true, "resumeScope", true), 204);
        String otherMonitor = "/mailbox/accounts/" + otherId + "/monitor";
        long generation = jdbc.queryForObject("SELECT generation FROM mailbox_monitor WHERE owner_id = 1", Long.class);
        long alphaRevision = jdbc.queryForObject("SELECT revision FROM mailbox_account WHERE id = ?", Long.class, alphaId);
        require("PUT", otherMonitor, Map.of("listening", true), 204);
        var both = require("GET", "/mailbox", null, 200);
        assertThat(both.path("selectedOnly").asBoolean()).isTrue();
        assertThat(both.path("selectedAccountIds").valueStream().map(JsonNode::asString).toList()).containsExactlyInAnyOrder(alphaId, otherId);
        assertThat(jdbc.queryForObject("SELECT generation FROM mailbox_monitor WHERE owner_id = 1", Long.class)).isEqualTo(generation);
        assertThat(jdbc.queryForObject("SELECT revision FROM mailbox_account WHERE id = ?", Long.class, alphaId)).isEqualTo(alphaRevision);
        send(other, otherAddress, "新增监听账号仍收件", "验证码 345604", false);
        send(alpha, ALIAS, "原监听账号继续收件", "验证码 345605", false);
        until(() -> require("GET", otherHistory, null, 200).path("total").asInt() == 2
                && require("GET", alphaAliasHistory, null, 200).path("total").asInt() == 4);

        require("PUT", otherMonitor, Map.of("listening", false), 204);
        require("PUT", otherMonitor, Map.of("listening", false), 204);
        assertThat(require("GET", "/mailbox", null, 200).path("selectedAccountIds").valueStream()
                .map(JsonNode::asString).toList()).containsExactly(alphaId);
        send(other, otherAddress, "停止后暂不收取", "验证码 345606", false);
        send(alpha, ALIAS, "其他账号仍在监听", "验证码 345607", false);
        until(() -> require("GET", alphaAliasHistory, null, 200).path("total").asInt() == 5);
        assertThat(require("GET", otherHistory, null, 200).path("total").asInt()).isEqualTo(2);

        require("PUT", "/mailbox/monitor", Map.of("listening", true), 204);
        until(() -> require("GET", otherHistory, null, 200).path("total").asInt() == 3);
        assertThat(require("GET", "/mailbox", null, 200).path("focusedAccountId").isNull()).isTrue();
        assertThat(require("GET", "/mailbox?accountId=" + otherId + "&recipient=" + ALIAS, null, 200)
                .path("latestCode").path("code").asString()).isEqualTo("345601");
        require("PUT", "/mailbox/monitor", Map.of("listening", true, "accountId", otherId), 204);
        require("DELETE", "/mailbox/accounts/" + otherId, null, 204);
        var removed = require("GET", "/mailbox", null, 200);
        assertThat(removed.path("focusedAccountId").isNull()).isTrue();
        assertThat(removed.path("listening").asBoolean()).isFalse();
        assertThat(require("GET", otherHistory, null, 200).path("total").asInt()).isEqualTo(3);
        System.out.println("PASS: scheduled and manual IMAPS, independent start and stop, resume all, and removal.");
    }

    private void verifyBrowser(GreenMailUser lateArrival, String lateMailbox, GreenMailUser alpha) throws Exception {
        Path script = Path.of("..", "frontend", "scripts", "check-mailbox-console.mjs").toAbsolutePath();
        Path report = storage.resolve("mailbox-browser.log");
        Path arrivalTrigger = storage.resolve("browser-mail-arrival");
        Path aliasReceiptTrigger = storage.resolve("browser-mail-arrival-alias-receipt");
        Path batchLimitTrigger = storage.resolve("browser-mail-arrival-batch-limit");
        var browser = new ProcessBuilder("node", script.toString()).redirectErrorStream(true).redirectOutput(report.toFile());
        browser.environment().putAll(Map.of("MAILBOX_TEST_API_PORT", Integer.toString(apiPort),
                "MAILBOX_TEST_SITE_PORT", Integer.toString(webPort), "MAILBOX_TEST_WEB_PASSWORD", WEB_PASSWORD,
                "MAILBOX_TEST_IMAP_CREDENTIAL", SECRET, "MAILBOX_TEST_LINK", LINK,
                "MAILBOX_TEST_ARRIVAL_TRIGGER", arrivalTrigger.toString()));
        Process process = browser.start();
        boolean sent = false;
        boolean aliasReceiptSent = false;
        boolean batchLimitSet = false;
        long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        try {
            while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
                if (!sent && Files.exists(arrivalTrigger)) {
                    String id = jdbc.queryForObject("SELECT id FROM mailbox_account WHERE email = ?", String.class, lateMailbox);
                    String alias = "workbench-browser-fixture@private.icloud.com";
                    registerFixtureAlias(id, alias);
                    var forwarded = message(alias, "实时到达的邮件", "测试账号置顶和新邮件标记", false);
                    forwarded.setHeader("Delivered-To", lateMailbox);
                    lateArrival.deliver(forwarded);
                    sent = true;
                }
                if (!aliasReceiptSent && Files.exists(aliasReceiptTrigger)) {
                    Boolean afterClaim = jdbc.queryForObject("""
                            SELECT UTC_TIMESTAMP(6) >= claimed_at + INTERVAL 1 SECOND FROM mailbox_hme_address WHERE address = ?
                            """, Boolean.class, BROWSER_POOL_ALIAS);
                    if (Boolean.TRUE.equals(afterClaim)) {
                        var receipt = message(BROWSER_POOL_ALIAS, "地址池收到来信", "验证码 768890\n验证链接 " + LINK, false);
                        receipt.setHeader("Delivered-To", FIRST);
                        alpha.deliver(receipt);
                        aliasReceiptSent = true;
                    }
                }
                if (!batchLimitSet && Files.exists(batchLimitTrigger)) {
                    String id = jdbc.queryForObject("SELECT id FROM mailbox_hme_job WHERE label = ?", String.class, "取消重试验收");
                    String token = UUID.randomUUID().toString();
                    assertThat(jdbc.update("UPDATE mailbox_hme_job SET lease_token = ? WHERE id = ?", token, id)).isOne();
                    hme.deferRateLimited(id, token, 120);
                    batchLimitSet = true;
                }
                if (System.nanoTime() >= deadline) throw new IllegalStateException("Mailbox browser check timed out");
            }
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
        String output = Files.readString(report);
        assertThat(process.exitValue()).as("Browser output: %s", output).isZero();
        assertThat(sent).isTrue();
        assertThat(aliasReceiptSent).isTrue();
        assertThat(batchLimitSet).isTrue();
        System.out.print(output);
    }

    private void registerFixtureAlias(String mailboxId, String alias) {
        registerFixtureAlias(mailboxId, alias, false);
    }

    private void registerFixtureAlias(String mailboxId, String alias, boolean poolReady) {
        registerFixtureAlias(mailboxId, alias, poolReady, "91001");
    }

    private void registerFixtureAlias(String mailboxId, String alias, boolean poolReady, String identity) {
        String job = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO mailbox_hme_job (id, owner_id, mailbox_id, apple_identity, region, label,
                    requested_count, completed_count, state)
                SELECT ?, owner_id, id, ?, 'global', 'forwarding fixture', 1, 1, 'complete'
                FROM mailbox_account WHERE id = ?
                """, job, identity, mailboxId);
        jdbc.update("""
                INSERT INTO mailbox_hme_address (owner_id, address, mailbox_id, job_id, pool_ready)
                SELECT owner_id, ?, id, ?, ? FROM mailbox_account WHERE id = ?
                """, alias, job, poolReady, mailboxId);
    }

    private static Map<String, Object> account(String provider, String email, String secret) {
        return Map.of("provider", provider, "email", email, "credential", secret, "aliases", new String[]{ALIAS},
                "includeHistory", false, "syncAllFolders", false);
    }

    private static void send(GreenMailUser user, String recipient, String subject, String body, boolean html) throws Exception {
        user.deliver(message(recipient, subject, body, html));
    }

    private static void sendAlternatives(GreenMailUser user, String recipient, String subject, String text, String html) throws Exception {
        var message = message(recipient, subject, text, false);
        var alternatives = new MimeMultipart("alternative");
        var plainPart = new MimeBodyPart();
        plainPart.setText(text, "UTF-8");
        alternatives.addBodyPart(plainPart);
        var htmlPart = new MimeBodyPart();
        htmlPart.setText(html, "UTF-8", "html");
        alternatives.addBodyPart(htmlPart);
        message.setContent(alternatives);
        message.saveChanges();
        user.deliver(message);
    }

    private static void appendJunk(String subject, String body, boolean create) throws Exception {
        appendJunk(FIRST, subject, body, create);
    }

    private static void appendJunk(String recipient, String subject, String body, boolean create) throws Exception {
        appendFolder(recipient, "Junk", create, message(recipient, subject, body, false));
    }

    private static void appendFolder(String recipient, String path, boolean create, Message... messages) throws Exception {
        try (var store = folderFixtureStore(recipient)) {
            Folder folder = store.getFolder(path);
            if (create) assertThat(folder.create(Folder.HOLDS_MESSAGES)).isTrue();
            folder.appendMessages(messages);
        }
    }

    private static jakarta.mail.Store folderFixtureStore(String recipient) throws Exception {
        Properties properties = new Properties();
        properties.put("mail.imaps.ssl.socketFactory", trust);
        properties.setProperty("mail.imaps.ssl.checkserveridentity", "true");
        var store = Session.getInstance(properties).getStore("imaps");
        store.connect("127.0.0.1", first.getImaps().getPort(), recipient, SECRET);
        return store;
    }

    private static MimeMessage message(String recipient, String subject, String body, boolean html) throws Exception {
        var message = new MimeMessage(Session.getInstance(new Properties()));
        message.setFrom(new InternetAddress("sender@workbench.test"));
        message.setRecipients(RecipientType.TO, recipient);
        message.setHeader("Delivered-To", recipient);
        message.setSubject(subject, "UTF-8");
        if (html) message.setContent(body, "text/html; charset=UTF-8");
        else message.setText(body, "UTF-8");
        message.saveChanges();
        return message;
    }

    private int total(String recipient) {
        return require("GET", "/mailbox/messages" + (recipient.isEmpty() ? "" : "?recipient=" + recipient), null, 200)
                .path("total").asInt();
    }

    private boolean accountError(String accountId) {
        for (JsonNode account : require("GET", "/mailbox", null, 200).path("accounts")) {
            if (accountId.equals(account.path("id").asString())) return account.path("connectionError").isString();
        }
        return false;
    }

    private void until(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(40).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) throw new AssertionError("Mailbox did not reach expected polling state");
            Thread.sleep(150);
        }
    }

    private JsonNode require(String method, String path, Object data, int expected) {
        return require(method, path, data, expected, null);
    }

    private JsonNode require(String method, String path, Object data, int expected, String csrfToken) {
        var response = call(method, path, data, csrfToken);
        assertThat(response.statusCode()).as("%s %s %s", method, path, response.body()).isEqualTo(expected);
        return response.body().isEmpty() ? json.createObjectNode() : json.readTree(response.body());
    }

    private HttpResponse<String> call(String method, String path, Object data) {
        return call(method, path, data, null);
    }

    private HttpResponse<String> call(String method, String path, Object data, String csrfToken) {
        try {
            var request = HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(15));
            if (!method.equals("GET")) {
                var token = csrfToken == null ? require("GET", "/auth/csrf", null, 200).path("token").asString() : csrfToken;
                request.header("Origin", "http://127.0.0.1:" + webPort)
                        .header("X-CSRF-TOKEN", token);
            }
            if (data != null) request.header("Content-Type", "application/json");
            return http.send(request.method(method, data == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(data))).build(), HttpResponse.BodyHandlers.ofString());
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + apiPort + "/api/v1" + path);
    }
}
