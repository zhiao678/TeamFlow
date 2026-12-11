package com.teamflow.backend.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.teamflow.backend.entity.ConversationAttachment;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

public interface ConversationAttachmentMapper extends BaseMapper<ConversationAttachment> {

    @Select("""
            SELECT * FROM conversation_attachment
            WHERE conversation_id = #{conversationId}
              AND uploader_id = #{uploaderId}
              AND client_upload_id = #{clientUploadId}
            """)
    ConversationAttachment selectByUploadKey(@Param("conversationId") Long conversationId,
                                             @Param("uploaderId") Long uploaderId,
                                             @Param("clientUploadId") String clientUploadId);

    @Select("""
            SELECT ca.* FROM conversation_attachment ca
            JOIN message_attachment ma
              ON ma.conversation_id = ca.conversation_id AND ma.attachment_id = ca.id
            JOIN message m
              ON m.conversation_id = ma.conversation_id AND m.id = ma.message_id
            WHERE ca.id = #{id} AND ca.status = 'ATTACHED' AND m.status = 'VISIBLE'
            """)
    ConversationAttachment selectAttached(@Param("id") Long id);

    @Update("""
            UPDATE conversation_attachment
            SET status = 'ATTACHED', attached_at = CURRENT_TIMESTAMP
            WHERE id = #{id} AND conversation_id = #{conversationId}
              AND uploader_id = #{uploaderId} AND status = 'UPLOADED'
            """)
    int markAttached(@Param("id") Long id,
                     @Param("conversationId") Long conversationId,
                     @Param("uploaderId") Long uploaderId);

    @Select("""
            SELECT * FROM conversation_attachment
            WHERE status IN ('UPLOADED', 'EXPIRED') AND created_at < #{cutoff}
              AND object_deleted_at IS NULL
            ORDER BY created_at, id
            LIMIT #{limit}
            FOR UPDATE
            """)
    List<ConversationAttachment> selectExpiredUploads(@Param("cutoff") LocalDateTime cutoff,
                                                      @Param("limit") int limit);

    @Update("UPDATE conversation_attachment SET status = 'EXPIRED' WHERE id = #{id} AND status = 'UPLOADED'")
    int markExpired(@Param("id") Long id);

    @Update("""
            UPDATE conversation_attachment SET object_deleted_at = CURRENT_TIMESTAMP
            WHERE id = #{id} AND status = 'EXPIRED' AND object_deleted_at IS NULL
            """)
    int markObjectDeleted(@Param("id") Long id);
}
