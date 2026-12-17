package com.privatespace.modules.mailbox.mapper;

import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Alias;
import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Connection;
import com.privatespace.modules.mailbox.entity.MailboxHmeConnection;
import com.privatespace.modules.mailbox.entity.MailboxHmeJob;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface MailboxHmeMapper {
    String CONNECTION = "SELECT owner_id, id, mailbox_id, region, apple_identity, apple_partition, credential, display_name, needs_auth"
            + " FROM mailbox_hme_connection WHERE owner_id = #{owner}";
    String SELECT_CONNECTION = CONNECTION + " AND (#{id} IS NULL OR id = #{id}) ORDER BY created_at, id LIMIT 1";
    String JOB = "SELECT id, owner_id, mailbox_id, apple_identity, region, label, requested_count, completed_count, state, error,"
            + " candidate, reserve_started, failures, rate_limit_delay_seconds, next_attempt_at, lease_token FROM mailbox_hme_job";
    String APPLE_INACTIVE = """
            EXISTS (SELECT 1 FROM mailbox_hme_apple_address remote
                WHERE remote.owner_id = a.owner_id AND remote.address = a.address AND remote.state != 'active')
            """;
    String APPLE_ACTIVE = "NOT " + APPLE_INACTIVE;
    // A pre-V56 authorization may have been replaced. Group its addresses by a job UUID without exposing the DSID.
    String ACCOUNT_ID = """
            COALESCE(c.id, (SELECT MIN(old_job.id) FROM mailbox_hme_job old_job
                WHERE old_job.owner_id = j.owner_id AND old_job.apple_identity = j.apple_identity))
            """;
    String POOL_TABLES = """
            mailbox_hme_address a
            JOIN mailbox_hme_job j ON j.owner_id = a.owner_id AND j.id = a.job_id
            LEFT JOIN mailbox_hme_connection c ON c.owner_id = j.owner_id AND c.apple_identity = j.apple_identity
            """;
    String POOL_FROM = " FROM " + POOL_TABLES;
    String ACCOUNT_FILTER = " AND (#{poolAccountId} IS NULL OR " + ACCOUNT_ID + " = #{poolAccountId}) ";

    @Select("SELECT DISTINCT " + ACCOUNT_ID + " AS account_id " + POOL_FROM
            + " WHERE a.owner_id = #{owner} AND c.id IS NULL ORDER BY account_id")
    List<String> historicalAccountIds(int owner);

    String ALIAS = """
            SELECT a.address, a.mailbox_id, a.created_at,
                CASE WHEN a.consumed_at IS NOT NULL THEN 'consumed'
                     WHEN a.claimed_at IS NOT NULL THEN 'claimed'
                     WHEN
            """ + APPLE_INACTIVE + """
                     THEN 'unavailable'
                     WHEN NOT a.pool_ready THEN 'review'
                     ELSE 'available' END AS pool_state,
                a.claimed_at, a.claim_note, a.consumed_at, a.consumption_source,
            """ + ACCOUNT_ID + " AS pool_account_id " + POOL_FROM;
    String HAS_MAILBOX = """
            EXISTS (SELECT 1 FROM mailbox_account m WHERE m.owner_id = a.owner_id AND m.id = a.mailbox_id)
            """;
    String AVAILABLE = "a.removed_at IS NULL AND a.pool_ready = TRUE AND a.claimed_at IS NULL AND a.consumed_at IS NULL AND " + HAS_MAILBOX
            + " AND " + APPLE_ACTIVE;
    String POOL_FILTER = """
            AND a.removed_at IS NULL
            <if test="filter == 'review'">AND a.pool_ready = FALSE AND a.consumed_at IS NULL AND
            """ + APPLE_ACTIVE + """
            </if>
            <if test="filter == 'claimed'">AND a.claimed_at IS NOT NULL</if>
            <if test="filter == 'awaiting'">AND a.claimed_at IS NOT NULL AND a.consumed_at IS NULL</if>
            <if test="filter == 'consumed'">AND a.consumed_at IS NOT NULL</if>
            <if test="filter == 'available'">AND
            """ + AVAILABLE + "</if>";
    // The stored address is ASCII, while search input may contain any Unicode characters.
    String POOL_SEARCH = " AND LOCATE(#{search}, CONVERT(LOWER(a.address) USING utf8mb4) COLLATE utf8mb4_bin) > 0 ";
    String CAN_CLAIM = "a.owner_id = #{owner} AND " + AVAILABLE;
    String SELECTED_ADDRESSES = """
            <if test="addresses != null">
              AND a.address IN
              <foreach collection="addresses" item="address" open="(" separator="," close=")">#{address}</foreach>
            </if>
            """;
    String AVAILABLE_ADDRESSES = "SELECT a.address " + POOL_FROM + " WHERE " + CAN_CLAIM + ACCOUNT_FILTER + SELECTED_ADDRESSES
            + " ORDER BY a.created_at DESC, a.address";

    @Update("<script>UPDATE " + POOL_TABLES + " SET a.removed_at = UTC_TIMESTAMP(6)"
            + " WHERE a.owner_id = #{owner} AND a.removed_at IS NULL " + ACCOUNT_FILTER
            + " AND a.address IN <foreach collection='addresses' item='address' open='(' separator=',' close=')'>"
            + "#{address}</foreach></script>")
    int removeFromPool(int owner, List<String> addresses, String poolAccountId);

    @Update("""
            UPDATE mailbox_hme_address a
            JOIN mailbox_hme_job j ON j.owner_id = a.owner_id AND j.id = a.job_id
            JOIN mailbox_hme_apple_address remote ON remote.owner_id = j.owner_id
                AND remote.apple_identity = j.apple_identity AND remote.address = a.address
            SET a.removed_at = UTC_TIMESTAMP(6)
            WHERE a.owner_id = #{owner} AND remote.apple_identity = #{identity} AND remote.anonymous_id = #{id}
                AND remote.state = 'deleted' AND a.removed_at IS NULL
            """)
    int removeDeletedAppleAddress(int owner, String identity, String id);

    @Select("SELECT id, mailbox_id, region, display_name, needs_auth FROM mailbox_hme_connection WHERE owner_id = #{owner} ORDER BY created_at, id")
    List<Connection> connections(int owner);

    @Select(SELECT_CONNECTION)
    MailboxHmeConnection connection(int owner, String id);

    @Select(SELECT_CONNECTION + " FOR UPDATE")
    MailboxHmeConnection lockConnection(int owner, String id);

    @Select(CONNECTION + " AND apple_identity = #{identity}")
    MailboxHmeConnection byAppleIdentity(int owner, String identity);

    @Select(CONNECTION + " AND apple_identity = #{identity} FOR UPDATE")
    MailboxHmeConnection lockAppleIdentity(int owner, String identity);

    @Insert("""
            INSERT INTO mailbox_hme_connection (owner_id, id, mailbox_id, region, apple_identity, apple_partition, credential, display_name)
            VALUES (#{ownerId}, #{id}, #{mailboxId}, #{region}, #{appleIdentity}, #{applePartition}, #{credential}, #{displayName}) AS incoming
            ON DUPLICATE KEY UPDATE mailbox_id = incoming.mailbox_id, region = incoming.region,
              apple_partition = incoming.apple_partition, credential = incoming.credential,
              display_name = incoming.display_name, needs_auth = FALSE
            """)
    void saveConnection(MailboxHmeConnection connection);

    @Update("UPDATE mailbox_hme_connection SET needs_auth = TRUE WHERE owner_id = #{owner} AND id = #{id} AND credential = #{credential}")
    int markNeedsAuth(int owner, String id, byte[] credential);

    @Select(JOB + " WHERE owner_id = #{owner} AND apple_identity = #{identity} ORDER BY created_at DESC, id DESC LIMIT 1")
    MailboxHmeJob latest(int owner, String identity);

    @Select(JOB + " WHERE owner_id = #{owner} AND apple_identity = (SELECT apple_identity FROM mailbox_hme_connection"
            + " WHERE owner_id = #{owner} AND id = #{id}) ORDER BY created_at DESC, id DESC LIMIT 1")
    MailboxHmeJob latestForConnection(int owner, String id);

    @Select(JOB + " WHERE id = #{id} AND lease_token = #{token} FOR UPDATE")
    MailboxHmeJob lockClaim(String id, String token);

    @Select(JOB + """
             WHERE state IN ('queued', 'waiting') AND next_attempt_at <= UTC_TIMESTAMP(6)
               AND (lease_until IS NULL OR lease_until < UTC_TIMESTAMP(6))
             ORDER BY next_attempt_at, created_at LIMIT 1
            """)
    MailboxHmeJob due();

    @Insert("""
            INSERT INTO mailbox_hme_job (id, owner_id, mailbox_id, apple_identity, region, label, requested_count)
            VALUES (#{id}, #{connection.ownerId}, #{connection.mailboxId}, #{connection.appleIdentity}, #{connection.region}, #{label}, #{count})
            """)
    void enqueue(String id, MailboxHmeConnection connection, String label, int count);

    @Update("""
            UPDATE mailbox_hme_job SET lease_token = #{token}, lease_until = UTC_TIMESTAMP(6) + INTERVAL 90 SECOND
            WHERE id = #{id} AND state IN ('queued', 'waiting') AND next_attempt_at <= UTC_TIMESTAMP(6)
              AND (lease_until IS NULL OR lease_until < UTC_TIMESTAMP(6))
            """)
    int claim(String id, String token);

    @Update("""
            UPDATE mailbox_hme_job SET candidate = #{candidate}, reserve_started = FALSE, failures = 0,
              state = 'queued', error = NULL, lease_token = NULL, lease_until = NULL, next_attempt_at = UTC_TIMESTAMP(6)
            WHERE id = #{id} AND lease_token = #{token}
            """)
    void recordCandidate(String id, String token, String candidate);

    @Update("UPDATE mailbox_hme_job SET reserve_started = TRUE WHERE id = #{id} AND lease_token = #{token}")
    int startReserve(String id, String token);

    @Update("""
            UPDATE mailbox_hme_job SET state = IF(completed_count + 1 >= requested_count, 'complete', 'queued'),
                completed_count = completed_count + 1, candidate = NULL, reserve_started = FALSE, failures = 0, rate_limit_delay_seconds = 0,
              error = NULL, lease_token = NULL, lease_until = NULL, next_attempt_at = UTC_TIMESTAMP(6)
            WHERE id = #{id} AND lease_token = #{token}
            """)
    void completeAddress(String id, String token);

    @Update("""
            UPDATE mailbox_hme_job SET state = #{state}, error = #{error}, failures = #{failures},
              next_attempt_at = TIMESTAMPADD(SECOND, #{delay}, UTC_TIMESTAMP(6)), lease_token = NULL, lease_until = NULL
            WHERE id = #{id} AND lease_token = #{token}
            """)
    void defer(String id, String token, String state, String error, int failures, int delay);

    @Update("""
            UPDATE mailbox_hme_job SET state = 'waiting', error = 'rate_limited',
                rate_limit_delay_seconds = #{delay},
                next_attempt_at = TIMESTAMPADD(SECOND, #{delay}, UTC_TIMESTAMP(6)), lease_token = NULL, lease_until = NULL
            WHERE id = #{id} AND lease_token = #{token}
            """)
    void deferRateLimited(String id, String token, int delay);

    @Update("""
            UPDATE mailbox_hme_job SET state = 'cancelled', error = NULL
            WHERE id = #{id} AND owner_id = #{owner} AND state = 'waiting' AND lease_token IS NULL
            """)
    int cancelWaitingRetry(String id, int owner);

    @Update("""
            UPDATE mailbox_hme_job SET state = 'queued', error = NULL, failures = 0, next_attempt_at = UTC_TIMESTAMP(6)
            WHERE id = #{id} AND owner_id = #{owner} AND state IN ('auth_required', 'failed')
            """)
    void resume(String id, int owner);

    @Update("""
            UPDATE mailbox_hme_job SET state = 'failed', error = 'mailbox_missing', lease_token = NULL, lease_until = NULL
            WHERE id = #{id} AND owner_id = #{owner} AND state IN ('queued', 'waiting', 'auth_required')
            """)
    void stopForMissingMailbox(String id, int owner);

    @Select("SELECT job_id FROM mailbox_hme_address WHERE owner_id = #{owner} AND address = #{address}")
    String addressJob(int owner, String address);

    @Insert("""
            INSERT INTO mailbox_hme_address (owner_id, address, mailbox_id, job_id, pool_ready)
            VALUES (#{ownerId}, #{candidate}, #{mailboxId}, #{id}, TRUE)
            """)
    void insertAddress(MailboxHmeJob job);

    @Select("<script>" + ALIAS + " WHERE a.owner_id = #{owner} " + ACCOUNT_FILTER + POOL_FILTER + POOL_SEARCH + """
            ORDER BY <if test="filter == 'claimed' or filter == 'awaiting'">a.claimed_at DESC,</if>
                <if test="filter == 'consumed'">a.consumed_at DESC,</if> a.created_at DESC, a.address
            LIMIT 15 OFFSET #{offset}
            </script>
            """)
    List<Alias> addresses(int owner, String filter, String search, String poolAccountId, int offset);

    @Select("<script>SELECT COUNT(*) " + POOL_FROM + " WHERE a.owner_id = #{owner} "
            + ACCOUNT_FILTER + POOL_FILTER + POOL_SEARCH + "</script>")
    int countAddresses(int owner, String filter, String search, String poolAccountId);

    @Select("SELECT COUNT(*) " + POOL_FROM + " WHERE " + CAN_CLAIM + ACCOUNT_FILTER)
    int countAvailable(int owner, String poolAccountId);

    @Select("<script>" + AVAILABLE_ADDRESSES + "</script>")
    List<String> availableAddresses(int owner, List<String> addresses, String poolAccountId);

    @Select("<script>" + AVAILABLE_ADDRESSES + " FOR UPDATE</script>")
    List<String> lockAvailableAddresses(int owner, List<String> addresses, String poolAccountId);

    @Update("<script>UPDATE mailbox_hme_address a SET consumed_at = UTC_TIMESTAMP(6), consumption_source = 'manual' WHERE "
            + CAN_CLAIM + SELECTED_ADDRESSES + "</script>")
    int markAvailableUsed(int owner, List<String> addresses);

    @Insert("""
            INSERT INTO mailbox_hme_export_receipt (owner_id, request_id, selection_key)
            VALUES (#{owner}, #{requestId}, #{selectionKey}) AS incoming
            ON DUPLICATE KEY UPDATE request_id = incoming.request_id
            """)
    void prepareExport(int owner, String requestId, String selectionKey);

    @Select("""
            SELECT selection_key, contents FROM mailbox_hme_export_receipt
            WHERE owner_id = #{owner} AND request_id = #{requestId} FOR UPDATE
            """)
    ExportReceipt exportReceipt(int owner, String requestId);

    @Update("""
            UPDATE mailbox_hme_export_receipt SET contents = #{contents}
            WHERE owner_id = #{owner} AND request_id = #{requestId}
            """)
    void completeExport(int owner, String requestId, String contents);

    record ExportReceipt(String selectionKey, String contents) {}

    @Select("SELECT a.address " + POOL_FROM + " WHERE " + CAN_CLAIM + ACCOUNT_FILTER + " ORDER BY RAND() LIMIT 1")
    String randomAvailable(int owner, String poolAccountId);

    @Select(ALIAS + " WHERE a.owner_id = #{owner} AND a.claim_request_id = #{requestId}")
    Alias claimedByRequest(int owner, String requestId);

    @Update("""
            UPDATE mailbox_hme_address a SET claimed_at = UTC_TIMESTAMP(6), claim_note = #{note},
                claim_request_id = #{requestId}
            WHERE a.address = #{address} AND
            """ + CAN_CLAIM)
    int claimAddress(int owner, String address, String requestId, String note);

    @Update("""
            <script>
            UPDATE mailbox_hme_address SET consumed_at = #{receivedAt},
                consumption_source = CASE WHEN #{sheerId} THEN 'sheerid' ELSE NULL END
            WHERE owner_id = #{owner} AND mailbox_id = #{mailboxId} AND consumed_at IS NULL
              AND (#{sheerId} OR claimed_at &lt; #{receivedAt})
              AND address IN
              <foreach collection="recipients" item="recipient" open="(" separator="," close=")">#{recipient}</foreach>
            </script>
            """)
    void consumeMatching(int owner, String mailboxId, List<String> recipients, LocalDateTime receivedAt, boolean sheerId);

    @Update("""
            <script>
            UPDATE mailbox_hme_address
            SET consumed_at = UTC_TIMESTAMP(6), consumption_source = 'manual'
            WHERE owner_id = #{owner} AND removed_at IS NULL AND consumed_at IS NULL AND address IN
              <foreach collection="addresses" item="address" open="(" separator="," close=")">#{address}</foreach>
            </script>
            """)
    int markUsed(int owner, List<String> addresses);

    @Update("""
            <script>
            UPDATE mailbox_hme_address a SET pool_ready = TRUE
            WHERE a.owner_id = #{owner} AND a.removed_at IS NULL AND a.pool_ready = FALSE AND a.claimed_at IS NULL AND a.consumed_at IS NULL
              AND a.address IN
              <foreach collection="addresses" item="address" open="(" separator="," close=")">#{address}</foreach>
              AND
            """ + HAS_MAILBOX + " AND " + APPLE_ACTIVE + "</script>")
    int addToPool(int owner, List<String> addresses);

    @Select("""
            <script>
            SELECT address FROM mailbox_hme_address WHERE owner_id = #{owner} AND mailbox_id = #{mailboxId}
              AND address IN
              <foreach collection="recipients" item="recipient" open="(" separator="," close=")">#{recipient}</foreach>
            </script>
            """)
    List<String> matchRecipients(int owner, String mailboxId, List<String> recipients);
}
