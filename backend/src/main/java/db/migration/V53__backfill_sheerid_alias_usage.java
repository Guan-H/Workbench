package db.migration;

import com.privatespace.modules.mailbox.entity.MailFolder;
import com.privatespace.modules.mailbox.service.impl.MailContent;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

import java.io.InputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDateTime;

/** Marks aliases with existing SheerID delivery evidence while preserving earlier usage records. */
public class V53__backfill_sheerid_alias_usage extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        backfill(context.getConnection());
    }

    public static void backfill(Connection connection) throws Exception {
        try (var aliases = connection.prepareStatement("""
                SELECT owner_id, mailbox_id, address FROM mailbox_hme_address WHERE consumed_at IS NULL
                """);
             var messages = connection.prepareStatement("""
                SELECT m.id, m.received_at, m.sender, m.source_folder
                FROM mailbox_message_recipient r
                JOIN mailbox_message m ON m.id = r.message_id AND m.owner_id = r.owner_id
                WHERE r.owner_id = ? AND r.address = ? AND m.mailbox_id = ? AND LOWER(m.sender) LIKE '%sheerid.com%'
                ORDER BY m.received_at, m.id
                """);
             var originals = connection.prepareStatement("SELECT raw_message FROM mailbox_message WHERE id = ?");
             var mark = connection.prepareStatement("""
                UPDATE mailbox_hme_address SET consumed_at = ?, consumption_source = 'sheerid'
                WHERE owner_id = ? AND address = ? AND consumed_at IS NULL
                """);
             var candidates = aliases.executeQuery()) {
            while (candidates.next()) {
                int owner = candidates.getInt("owner_id");
                String address = candidates.getString("address");
                messages.setInt(1, owner);
                messages.setString(2, address);
                messages.setString(3, candidates.getString("mailbox_id"));
                try (var history = messages.executeQuery()) {
                    while (history.next()) {
                        if (!MailContent.isSheerIdSender(history.getString("sender"))
                                || !delivered(history, originals, address)) continue;
                        mark.setObject(1, history.getObject("received_at", LocalDateTime.class));
                        mark.setInt(2, owner);
                        mark.setString(3, address);
                        mark.executeUpdate();
                        break;
                    }
                }
            }
        }
    }

    private static boolean delivered(ResultSet message, PreparedStatement originals, String address) throws Exception {
        String folder = message.getString("source_folder");
        if (MailFolder.INBOX.id().equals(folder) || MailFolder.SPAM.id().equals(folder)) return true;
        originals.setLong(1, message.getLong("id"));
        try (var source = originals.executeQuery()) {
            if (!source.next()) return false;
            try (InputStream raw = source.getBinaryStream("raw_message")) {
                return MailContent.wasDeliveredTo(raw, address);
            }
        }
    }
}
