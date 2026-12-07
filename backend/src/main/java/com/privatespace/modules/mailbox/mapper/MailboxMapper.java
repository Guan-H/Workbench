package com.privatespace.modules.mailbox.mapper;

import com.privatespace.modules.mailbox.dto.MailboxDtos.NewArrival;
import com.privatespace.modules.mailbox.entity.MailboxAccountEntity;
import com.privatespace.modules.mailbox.entity.MailboxBackfillFolder;
import com.privatespace.modules.mailbox.entity.MailboxFolderCursor;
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
            + " watch_spam, spam_folder, spam_uid_validity, spam_last_uid, spam_error,"
            + " sync_all_folders, include_folder_history, folder_discovery_error, backfill_state, backfill_error, created_at, monitor_selected,"
            + " backfill_latest, local_cleared_at";
    String MESSAGE_FIELDS = """
            m.id, m.received_at, m.sender, m.subject, m.recipient, m.recipients, m.code, m.source_folder, m.remote_folder,
            (SELECT h.address FROM mailbox_hme_address h
             JOIN mailbox_message_recipient r ON r.owner_id = h.owner_id AND r.message_id = m.id
                 AND r.address = CONVERT(h.address USING utf8mb4) COLLATE utf8mb4_bin
             WHERE h.owner_id = m.owner_id AND h.mailbox_id = m.mailbox_id
             ORDER BY (r.address = m.recipient) DESC, h.address LIMIT 1) AS hidden_recipient
            """;
    String MESSAGE_FILTER = """
            <if test="accountId != null">AND m.mailbox_id = #{accountId}</if>
            <if test="address != null">
                AND EXISTS (SELECT 1 FROM mailbox_message_recipient r
                            WHERE r.owner_id = m.owner_id AND r.message_id = m.id AND r.address = #{address})
            </if>
            """;
    String FOLDER_FILTER = "<if test=\"folder != null\">AND m.remote_folder = #{folder}</if>";

    @Select("SELECT " + ACCOUNT_FIELDS + " FROM mailbox_account WHERE owner_id = #{owner} ORDER BY created_at, id")
    List<MailboxAccountEntity> accounts(int owner);

    @Select("""
            SELECT a.id AS account_id, CAST(MAX(m.id) AS CHAR) AS message_id
            FROM mailbox_account a JOIN mailbox_message m
              ON m.mailbox_id = a.id AND m.owner_id = a.owner_id AND m.new_arrival = TRUE AND m.id > a.seen_arrival_id
            WHERE a.owner_id = #{owner}
            GROUP BY a.id ORDER BY MAX(m.id) DESC
            """)
    List<NewArrival> newArrivals(int owner);

    @Update("""
            UPDATE mailbox_account a SET seen_arrival_id = #{messageId}
            WHERE a.owner_id = #{owner} AND a.id = #{id} AND a.seen_arrival_id < #{messageId}
              AND EXISTS (SELECT 1 FROM mailbox_message m WHERE m.id = #{messageId} AND m.owner_id = a.owner_id
                          AND m.mailbox_id = a.id AND m.new_arrival = TRUE)
            """)
    void markArrivalSeen(int owner, String id, long messageId);

    @Select("SELECT " + ACCOUNT_FIELDS + " FROM mailbox_account WHERE owner_id = #{owner} AND id = #{id}")
    MailboxAccountEntity account(int owner, String id);

    @Select("SELECT " + ACCOUNT_FIELDS + " FROM mailbox_account WHERE owner_id = #{owner} AND id = #{id} FOR UPDATE")
    MailboxAccountEntity lockAccount(int owner, String id);

    @Select("SELECT " + ACCOUNT_FIELDS + " FROM mailbox_account WHERE enabled = TRUE")
    List<MailboxAccountEntity> enabledAccounts();

    @Select("SELECT " + ACCOUNT_FIELDS + " FROM mailbox_account WHERE backfill_state = 'running'")
    List<MailboxAccountEntity> backfillingAccounts();

    @Select("SELECT owner_id, listening, generation, selected_only FROM mailbox_monitor WHERE owner_id = #{owner}")
    MailboxMonitorEntity monitor(int owner);

    @Select("SELECT owner_id, listening, generation, selected_only FROM mailbox_monitor WHERE owner_id = #{owner} FOR UPDATE")
    MailboxMonitorEntity lockMonitor(int owner);

    @Select("SELECT owner_id, listening, generation, selected_only FROM mailbox_monitor WHERE listening = TRUE")
    List<MailboxMonitorEntity> activeMonitors();

    @Insert("""
            INSERT INTO mailbox_monitor (owner_id, listening) VALUES (#{owner}, #{listening})
            ON DUPLICATE KEY UPDATE owner_id = owner_id
            """)
    void ensureMonitor(int owner, boolean listening);

    @Update("""
            UPDATE mailbox_monitor
               SET generation = generation + (listening <> #{listening} OR selected_only <> #{selectedOnly}),
                   listening = #{listening}, selected_only = #{selectedOnly}
             WHERE owner_id = #{owner}
            """)
    void setMonitor(int owner, boolean listening, boolean selectedOnly);

    @Update("""
            UPDATE mailbox_account SET monitor_selected = FALSE, revision = revision + 1
            WHERE owner_id = #{owner} AND monitor_selected = TRUE AND NOT (id <=> #{keepId})
            """)
    void clearMonitorSelection(int owner, String keepId);

    @Update("""
            UPDATE mailbox_account SET monitor_selected = #{selected}, enabled = #{enabled}, revision = revision + 1
            WHERE owner_id = #{owner} AND id = #{id} AND (monitor_selected <> #{selected} OR enabled <> #{enabled})
            """)
    int setMonitorSelected(int owner, String id, boolean selected, boolean enabled);

    @Select("SELECT EXISTS (SELECT 1 FROM mailbox_account WHERE owner_id = #{owner} AND monitor_selected = TRUE)")
    boolean hasMonitorSelection(int owner);

    @Insert("""
            INSERT INTO mailbox_account (id, owner_id, provider, email, aliases, credential, uid_validity,
                                         last_uid, last_checked_at, watch_spam, spam_folder, spam_uid_validity, spam_last_uid,
                                         spam_error, sync_all_folders, include_folder_history)
            VALUES (#{id}, #{ownerId}, #{provider}, #{email}, #{aliases}, #{credential}, #{uidValidity},
                    #{lastUid}, UTC_TIMESTAMP(6), #{watchSpam}, #{spamFolder}, #{spamUidValidity}, #{spamLastUid},
                    #{spamError}, #{syncAllFolders}, #{includeFolderHistory})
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
                   watch_spam = #{watchSpam}, sync_all_folders = #{syncAllFolders},
                   folder_discovery_error = IF(#{syncAllFolders}, folder_discovery_error, NULL)
             WHERE owner_id = #{owner} AND id = #{id} AND revision = #{revision}
            """)
    int updateAccount(int owner, String id, long revision, String aliases, byte[] credential, boolean tested,
                      boolean watchSpam, String spamFolder, Long spamValidity, Long spamUid, String spamError, boolean syncAllFolders);

    @Update("""
            UPDATE mailbox_account SET sync_all_folders = TRUE, include_folder_history = TRUE, watch_spam = TRUE,
                enabled = FALSE, backfill_state = 'running', backfill_error = NULL, backfill_latest = #{latest}, revision = revision + 1
            WHERE owner_id = #{owner} AND id = #{id}
            """)
    void startBackfill(int owner, String id, boolean latest);

    @Delete("DELETE FROM mailbox_backfill_folder WHERE mailbox_id = #{id}")
    void clearBackfillPlan(String id);

    @Select("SELECT EXISTS (SELECT 1 FROM mailbox_backfill_folder WHERE mailbox_id = #{id})")
    boolean hasBackfillPlan(String id);

    @Insert("""
            INSERT INTO mailbox_backfill_folder (mailbox_id, remote_folder, source, uid_validity, last_uid, target_uid)
            VALUES (#{id}, #{folder.path}, #{folder.source}, #{folder.uidValidity}, #{folder.lastUid}, #{folder.targetUid})
            """)
    void insertBackfillFolder(String id, MailboxBackfillFolder folder);

    @Select("""
            SELECT remote_folder AS path, source, uid_validity, last_uid, target_uid FROM mailbox_backfill_folder
            WHERE mailbox_id = #{id} AND last_uid < target_uid ORDER BY remote_folder LIMIT 1
            """)
    MailboxBackfillFolder nextBackfillFolder(String id);

    @Update("UPDATE mailbox_backfill_folder SET last_uid = #{uid} WHERE mailbox_id = #{id} AND remote_folder = #{path}")
    void advanceBackfill(String id, String path, long uid);

    @Update("""
            UPDATE mailbox_account SET backfill_state = #{state}, backfill_error = #{error}
            WHERE owner_id = #{owner} AND id = #{id}
            """)
    void finishBackfill(int owner, String id, String state, String error);

    @Select("SELECT remote_folder, uid_validity, last_uid, error_code FROM mailbox_folder_cursor WHERE mailbox_id = #{id} AND remote_folder = #{path}")
    MailboxFolderCursor folderCursor(String id, String path);

    @Select("SELECT remote_folder, uid_validity, last_uid, error_code FROM mailbox_folder_cursor WHERE mailbox_id = #{id} ORDER BY remote_folder")
    List<MailboxFolderCursor> folderCursors(String id);

    @Insert("""
            INSERT INTO mailbox_folder_cursor (mailbox_id, remote_folder, uid_validity, last_uid)
            VALUES (#{id}, #{path}, #{validity}, #{uid}) AS synced
            ON DUPLICATE KEY UPDATE uid_validity = synced.uid_validity, last_uid = synced.last_uid, error_code = NULL
            """)
    void markFolderRead(String id, String path, long validity, long uid);

    @Insert("""
            INSERT INTO mailbox_folder_cursor (mailbox_id, remote_folder, error_code) VALUES (#{id}, #{path}, #{error}) AS failed
            ON DUPLICATE KEY UPDATE error_code = failed.error_code
            """)
    void markFolderError(String id, String path, String error);

    @Update("UPDATE mailbox_account SET folder_discovery_error = #{error} WHERE owner_id = #{owner} AND id = #{id}")
    void markFolderDiscovery(int owner, String id, String error);

    @Update("""
            UPDATE mailbox_account SET enabled = #{enabled}, revision = revision + 1
             WHERE owner_id = #{owner} AND id = #{id} AND enabled <> #{enabled}
            """)
    int setEnabled(int owner, String id, boolean enabled);

    @Delete("""
            <script>
            DELETE FROM mailbox_account WHERE owner_id = #{owner} AND id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    int removeAccounts(int owner, List<String> ids);

    @Update("""
            UPDATE mailbox_account SET local_cleared_at = UTC_TIMESTAMP(), revision = revision + 1,
                backfill_state = NULL, backfill_error = NULL, backfill_latest = FALSE
            WHERE owner_id = #{owner} AND id = #{id}
            """)
    void markLocalCleared(int owner, String id);

    @Delete("""
            <script>
            DELETE FROM mailbox_message WHERE owner_id = #{owner} AND mailbox_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    void clearLocalMessages(int owner, List<String> ids);

    @Delete("""
            <script>
            DELETE FROM mailbox_message WHERE owner_id = #{owner} AND id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    int deleteMessages(int owner, List<Long> ids);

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
                recipient, recipients, code, body, raw_message, detail_status, verification_links, new_arrival)
            VALUES (#{owner}, #{account}, #{source}, #{path}, #{validity}, #{uid}, #{receivedAt}, #{sender}, #{subject}, #{recipient},
                    #{recipients}, #{code}, #{body}, #{raw}, #{detailStatus}, #{links}, #{newArrival})
            ON DUPLICATE KEY UPDATE id = id
            """)
    void insertMessage(int owner, String account, String source, String path, long validity, long uid, LocalDateTime receivedAt, String sender,
                       String subject, String recipient, String recipients, String code, String body,
                       byte[] raw, String detailStatus, String links, boolean newArrival);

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

    @Select("<script>SELECT COUNT(*) FROM mailbox_message m WHERE m.owner_id = #{owner}" + MESSAGE_FILTER + FOLDER_FILTER + "</script>")
    long countHistory(int owner, String accountId, String address, String folder);

    @Select("<script>SELECT " + MESSAGE_FIELDS + " FROM mailbox_message m WHERE m.owner_id = #{owner}" + MESSAGE_FILTER + FOLDER_FILTER
            + " ORDER BY m.received_at DESC, m.id DESC LIMIT #{pageSize} OFFSET #{offset}</script>")
    List<MailboxMessageSummary> history(int owner, String accountId, String address, String folder, int pageSize, long offset);

    @Select("<script>SELECT " + MESSAGE_FIELDS + " FROM mailbox_message m WHERE m.owner_id = #{owner} AND m.code IS NOT NULL"
            + " AND m.source_folder IN ('inbox', 'spam')"
            + MESSAGE_FILTER + """
             <if test="selectedOnly">
                 AND EXISTS (SELECT 1 FROM mailbox_account a WHERE a.owner_id = m.owner_id AND a.id = m.mailbox_id
                             AND a.monitor_selected = TRUE AND a.enabled = TRUE)
             </if>
             ORDER BY m.received_at DESC, m.id DESC LIMIT 1</script>
            """)
    MailboxMessageSummary latestCode(int owner, String accountId, String address, boolean selectedOnly);

    @Select("SELECT " + MESSAGE_FIELDS + " FROM mailbox_message m WHERE m.owner_id = #{owner} AND m.id = #{id}")
    MailboxMessageSummary summary(int owner, long id);

    @Select("SELECT " + MESSAGE_FIELDS + ", m.body, IF(#{includeSource}, m.raw_message, NULL) AS raw_message, m.detail_status, m.verification_links "
            + "FROM mailbox_message m WHERE m.owner_id = #{owner} AND m.id = #{id}")
    MailboxMessageEntity detail(int owner, long id, boolean includeSource);
}
