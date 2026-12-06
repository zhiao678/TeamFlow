package com.teamflow.backend.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface MessageAttachmentMapper {
    @Insert("""
            INSERT INTO message_attachment (conversation_id, message_id, attachment_id, sort_order)
            VALUES (#{conversationId}, #{messageId}, #{attachmentId}, #{sortOrder})
            """)
    void insert(@Param("conversationId") Long conversationId,
                @Param("messageId") Long messageId,
                @Param("attachmentId") Long attachmentId,
                @Param("sortOrder") int sortOrder);

    @Select("""
            <script>
            SELECT ma.message_id, ca.id, ca.original_name, ca.content_type, ca.size_bytes, ca.width, ca.height
            FROM message_attachment ma
            JOIN conversation_attachment ca
              ON ca.conversation_id = ma.conversation_id AND ca.id = ma.attachment_id
            WHERE ma.conversation_id = #{conversationId} AND ma.message_id IN
            <foreach collection="messageIds" item="messageId" open="(" separator="," close=")">
              #{messageId}
            </foreach>
            ORDER BY ma.message_id, ma.sort_order
            </script>
            """)
    List<AttachmentRow> selectForMessages(@Param("conversationId") Long conversationId,
                                          @Param("messageIds") List<Long> messageIds);

    record AttachmentRow(Long messageId, Long id, String originalName, String contentType, Long sizeBytes,
                         Integer width, Integer height) {
    }
}
