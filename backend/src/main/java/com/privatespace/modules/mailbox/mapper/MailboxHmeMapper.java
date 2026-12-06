package com.privatespace.modules.mailbox.mapper;

import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.Alias;
import com.privatespace.modules.mailbox.entity.MailboxHmeConnection;
import com.privatespace.modules.mailbox.entity.MailboxHmeJob;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface MailboxHmeMapper {
    String CONNECTION = "SELECT owner_id, mailbox_id, region, apple_identity, apple_partition, credential, needs_auth"
            + " FROM mailbox_hme_connection WHERE owner_id = #{owner}";
    String JOB = "SELECT id, owner_id, mailbox_id, apple_identity, region, label, requested_count, completed_count, state, error,"
            + " candidate, reserve_started, failures, next_attempt_at, lease_token FROM mailbox_hme_job";

    @Select(CONNECTION)
    MailboxHmeConnection connection(int owner);

    @Select(CONNECTION + " FOR UPDATE")
    MailboxHmeConnection lockConnection(int owner);

    @Insert("""
            INSERT INTO mailbox_hme_connection (owner_id, mailbox_id, region, apple_identity, apple_partition, credential)
            VALUES (#{ownerId}, #{mailboxId}, #{region}, #{appleIdentity}, #{applePartition}, #{credential}) AS incoming
            ON DUPLICATE KEY UPDATE mailbox_id = incoming.mailbox_id, region = incoming.region,
              apple_identity = incoming.apple_identity, apple_partition = incoming.apple_partition,
              credential = incoming.credential, needs_auth = FALSE
            """)
    void saveConnection(MailboxHmeConnection connection);

    @Update("UPDATE mailbox_hme_connection SET needs_auth = TRUE WHERE owner_id = #{owner} AND credential = #{credential}")
    int markNeedsAuth(int owner, byte[] credential);

    @Select(JOB + " WHERE owner_id = #{owner} ORDER BY created_at DESC, id DESC LIMIT 1")
    MailboxHmeJob latest(int owner);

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
              completed_count = completed_count + 1, candidate = NULL, reserve_started = FALSE, failures = 0,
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
            INSERT INTO mailbox_hme_address (owner_id, address, mailbox_id, job_id)
            VALUES (#{ownerId}, #{candidate}, #{mailboxId}, #{id})
            """)
    void insertAddress(MailboxHmeJob job);

    @Select("""
            SELECT address, mailbox_id, created_at FROM mailbox_hme_address
            WHERE owner_id = #{owner} ORDER BY created_at DESC, address LIMIT 15 OFFSET #{offset}
            """)
    List<Alias> addresses(int owner, int offset);

    @Select("SELECT COUNT(*) FROM mailbox_hme_address WHERE owner_id = #{owner}")
    int countAddresses(int owner);

    @Select("""
            <script>
            SELECT address FROM mailbox_hme_address WHERE owner_id = #{owner} AND mailbox_id = #{mailboxId}
              AND address IN
              <foreach collection="recipients" item="recipient" open="(" separator="," close=")">#{recipient}</foreach>
            </script>
            """)
    List<String> matchRecipients(int owner, String mailboxId, List<String> recipients);
}
