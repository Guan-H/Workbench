package com.privatespace.modules.mailbox.mapper;

import com.privatespace.modules.mailbox.entity.MailboxAccountEntity;
import com.privatespace.modules.mailbox.entity.MailboxMessageEntity;
import com.privatespace.modules.mailbox.entity.MailboxMessageSummary;
import com.privatespace.modules.mailbox.entity.MailboxMonitorEntity;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface MailboxMapper {
    String ACCOUNT_FIELDS = "id, owner_id, provider, email, aliases, credential, enabled, revision,"
            + " uid_validity, last_uid, last_checked_at, connection_error,"
            + " watch_spam, spam_folder, spam_uid_validity, spam_last_uid, spam_error";
    String MESSAGE_FIELDS = "m.id, m.received_at, m.sender, m.subject, m.recipient, m.recipients, m.code, m.source_folder";
    String ADDRESS_FILTER = """
            <if test="address != null">
                AND EXISTS (SELECT 1 FROM mailbox_message_recipient r
                            WHERE r.owner_id = m.owner_id AND r.message_id = m.id AND r.address = #{address})
            </if>
            """;

    @Select("SELECT " + ACCOUNT_FIELDS + " FROM mailbox_account WHERE owner_id = #{owner} ORDER BY created_at, id")
    List<MailboxAccountEntity> accounts(int owner);

    @Select("SELECT " + ACCOUNT_FIELDS + " FROM mailbox_account WHERE owner_id = #{owner} AND id = #{id}")
    MailboxAccountEntity account(int owner, String id);

    @Select("SELECT " + ACCOUNT_FIELDS + " FROM mailbox_account WHERE owner_id = #{owner} AND id = #{id} FOR UPDATE")
    MailboxAccountEntity lockAccount(int owner, String id);

    @Select("SELECT " + ACCOUNT_FIELDS + " FROM mailbox_account WHERE enabled = TRUE")
    List<MailboxAccountEntity> enabledAccounts();

    @Select("SELECT owner_id, listening, generation FROM mailbox_monitor WHERE owner_id = #{owner}")
    MailboxMonitorEntity monitor(int owner);

    @Select("SELECT owner_id, listening, generation FROM mailbox_monitor WHERE owner_id = #{owner} FOR UPDATE")
    MailboxMonitorEntity lockMonitor(int owner);

    @Select("SELECT owner_id, listening, generation FROM mailbox_monitor WHERE listening = TRUE")
    List<MailboxMonitorEntity> activeMonitors();

    @Insert("""
            INSERT INTO mailbox_monitor (owner_id, listening) VALUES (#{owner}, TRUE)
            ON DUPLICATE KEY UPDATE owner_id = owner_id
            """)
    void ensureMonitor(int owner);

    @Insert("""
            INSERT INTO mailbox_monitor (owner_id, listening) VALUES (#{owner}, #{listening}) AS next_state
            ON DUPLICATE KEY UPDATE generation = generation + (mailbox_monitor.listening <> next_state.listening),
                                    listening = next_state.listening
            """)
    void setMonitor(int owner, boolean listening);

    @Insert("""
            INSERT INTO mailbox_account (id, owner_id, provider, email, aliases, credential, uid_validity,
                                         last_uid, last_checked_at, watch_spam, spam_folder, spam_uid_validity, spam_last_uid, spam_error)
            VALUES (#{id}, #{ownerId}, #{provider}, #{email}, #{aliases}, #{credential}, #{uidValidity},
                    #{lastUid}, UTC_TIMESTAMP(6), #{watchSpam}, #{spamFolder}, #{spamUidValidity}, #{spamLastUid}, #{spamError})
            """)
    void insertAccount(MailboxAccountEntity account);

    @Update("""
            UPDATE mailbox_account
               SET aliases = #{aliases}, credential = #{credential}, revision = revision + 1,
                   connection_error = IF(#{tested}, NULL, connection_error),
                   last_checked_at = IF(#{tested}, UTC_TIMESTAMP(6), last_checked_at),
                   spam_folder = IF(watch_spam = #{watchSpam}, spam_folder, #{spamFolder}),
                   spam_uid_validity = IF(watch_spam = #{watchSpam}, spam_uid_validity, #{spamValidity}),
                   spam_last_uid = IF(watch_spam = #{watchSpam}, spam_last_uid, #{spamUid}),
                   spam_error = IF(watch_spam = #{watchSpam}, spam_error, #{spamError}),
                   watch_spam = #{watchSpam}
             WHERE owner_id = #{owner} AND id = #{id} AND revision = #{revision}
            """)
    int updateAccount(int owner, String id, long revision, String aliases, byte[] credential, boolean tested,
                      boolean watchSpam, String spamFolder, Long spamValidity, Long spamUid, String spamError);

    @Update("""
            UPDATE mailbox_account SET enabled = #{enabled}, revision = revision + 1
             WHERE owner_id = #{owner} AND id = #{id} AND enabled <> #{enabled}
            """)
    int setEnabled(int owner, String id, boolean enabled);

    @Delete("DELETE FROM mailbox_account WHERE owner_id = #{owner} AND id = #{id}")
    int removeAccount(int owner, String id);

    @Update("""
            UPDATE mailbox_account SET uid_validity = #{validity}, last_uid = #{uid},
                                       last_checked_at = UTC_TIMESTAMP(6), connection_error = NULL
             WHERE owner_id = #{owner} AND id = #{id} AND revision = #{revision}
            """)
    void markRead(int owner, String id, long revision, long validity, long uid);

    @Update("""
            UPDATE mailbox_account SET last_checked_at = UTC_TIMESTAMP(6), connection_error = #{error}
             WHERE owner_id = #{owner} AND id = #{id} AND revision = #{revision}
            """)
    void markConnection(int owner, String id, long revision, String error);

    @Update("""
            UPDATE mailbox_account SET spam_folder = #{path}, spam_uid_validity = #{validity},
                                       spam_last_uid = #{uid}, spam_error = #{error}
             WHERE owner_id = #{owner} AND id = #{id} AND revision = #{revision} AND watch_spam = TRUE
            """)
    void markSpamRead(int owner, String id, long revision, String path, long validity, long uid, String error);

    @Update("""
            UPDATE mailbox_account SET spam_error = #{error}
             WHERE owner_id = #{owner} AND id = #{id} AND revision = #{revision} AND watch_spam = TRUE
            """)
    void markSpamConnection(int owner, String id, long revision, String error);

    @Insert("""
            INSERT INTO mailbox_message (owner_id, mailbox_id, source_folder, remote_folder, uid_validity, mail_uid, received_at, sender, subject,
                recipient, recipients, code, body, raw_message, detail_status, verification_links)
            VALUES (#{owner}, #{account}, #{source}, #{path}, #{validity}, #{uid}, #{receivedAt}, #{sender}, #{subject}, #{recipient},
                    #{recipients}, #{code}, #{body}, #{raw}, #{detailStatus}, #{links})
            ON DUPLICATE KEY UPDATE id = id
            """)
    void insertMessage(int owner, String account, String source, String path, long validity, long uid, LocalDateTime receivedAt, String sender,
                       String subject, String recipient, String recipients, String code, String body,
                       byte[] raw, String detailStatus, String links);

    @Select("""
            SELECT id FROM mailbox_message
             WHERE owner_id = #{owner} AND mailbox_id = #{account} AND remote_folder = #{path}
               AND uid_validity = #{validity} AND mail_uid = #{uid}
            """)
    long messageId(int owner, String account, String path, long validity, long uid);

    @Insert("""
            INSERT INTO mailbox_message_recipient (owner_id, message_id, address) VALUES (#{owner}, #{message}, #{address})
            ON DUPLICATE KEY UPDATE message_id = message_id
            """)
    void insertRecipient(int owner, long message, String address);

    @Select("<script>SELECT COUNT(*) FROM mailbox_message m WHERE m.owner_id = #{owner}" + ADDRESS_FILTER + "</script>")
    long countHistory(int owner, String address);

    @Select("<script>SELECT " + MESSAGE_FIELDS + " FROM mailbox_message m WHERE m.owner_id = #{owner}" + ADDRESS_FILTER
            + " ORDER BY m.received_at DESC, m.id DESC LIMIT #{pageSize} OFFSET #{offset}</script>")
    List<MailboxMessageSummary> history(int owner, String address, int pageSize, long offset);

    @Select("<script>SELECT " + MESSAGE_FIELDS + " FROM mailbox_message m WHERE m.owner_id = #{owner} AND m.code IS NOT NULL"
            + ADDRESS_FILTER + " ORDER BY m.received_at DESC, m.id DESC LIMIT 1</script>")
    MailboxMessageSummary latestCode(int owner, String address);

    @Select("SELECT " + MESSAGE_FIELDS + ", m.body, m.raw_message, m.detail_status, m.verification_links "
            + "FROM mailbox_message m WHERE m.owner_id = #{owner} AND m.id = #{id}")
    MailboxMessageEntity detail(int owner, long id);
}
