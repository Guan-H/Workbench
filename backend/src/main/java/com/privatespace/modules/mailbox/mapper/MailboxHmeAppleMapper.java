package com.privatespace.modules.mailbox.mapper;

import com.privatespace.modules.mailbox.dto.MailboxHmeDtos.AppleAddress;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface MailboxHmeAppleMapper {
    @Select("""
            SELECT COUNT(*) FROM mailbox_hme_apple_address
            WHERE owner_id = #{owner} AND apple_identity = #{identity} AND (#{filter} = 'all' OR state = #{filter})
            """)
    int count(int owner, String identity, String filter);

    @Select("""
            SELECT remote.anonymous_id AS id, remote.address, remote.label, remote.note, remote.forward_to,
                remote.created_at_ms AS created_at, remote.state,
                EXISTS (SELECT 1 FROM mailbox_hme_address a WHERE a.owner_id = remote.owner_id
                    AND a.address = remote.address AND a.consumed_at IS NOT NULL) AS pool_used
            FROM mailbox_hme_apple_address remote
            WHERE remote.owner_id = #{owner} AND remote.apple_identity = #{identity}
                AND (#{filter} = 'all' OR remote.state = #{filter})
            ORDER BY remote.created_at_ms DESC, remote.anonymous_id
            LIMIT #{pageSize} OFFSET #{offset}
            """)
    List<AppleAddress> addresses(int owner, String identity, String filter, int pageSize, int offset);

    @Update("""
            UPDATE mailbox_hme_apple_address SET state = 'unknown'
            WHERE owner_id = #{owner} AND apple_identity = #{identity} AND state IN ('active', 'inactive')
            """)
    void markUnverified(int owner, String identity);

    @Insert("""
            INSERT INTO mailbox_hme_apple_address (owner_id, apple_identity, anonymous_id, address, label, note,
                forward_to, created_at_ms, state)
            VALUES (#{owner}, #{identity}, #{alias.id}, #{alias.address}, #{alias.label}, #{alias.note},
                #{alias.forwardTo}, #{alias.createdAt}, #{alias.state}) AS incoming
            ON DUPLICATE KEY UPDATE address = incoming.address, label = incoming.label, note = incoming.note,
                forward_to = incoming.forward_to, created_at_ms = incoming.created_at_ms,
                state = IF(mailbox_hme_apple_address.state = 'deleted', 'deleted', incoming.state)
            """)
    void save(int owner, String identity, AppleAddress alias);

    @Update("""
            UPDATE mailbox_hme_apple_address SET state = #{next}
            WHERE owner_id = #{owner} AND apple_identity = #{identity} AND anonymous_id = #{id} AND state = #{expected}
            """)
    int changeState(int owner, String identity, String id, String expected, String next);
}
