package com.teamflow.backend.service.impl;

import com.teamflow.backend.common.auth.CurrentUserContext;
import com.teamflow.backend.common.exception.BusinessException;
import com.teamflow.backend.common.exception.ErrorCode;
import com.teamflow.backend.dto.MarkConversationReadRequest;
import com.teamflow.backend.dto.SendMessageRequest;
import com.teamflow.backend.entity.Conversation;
import com.teamflow.backend.entity.ConversationAttachment;
import com.teamflow.backend.entity.ConversationMember;
import com.teamflow.backend.entity.Message;
import com.teamflow.backend.entity.Recruitment;
import com.teamflow.backend.entity.TeamMember;
import com.teamflow.backend.entity.User;
import com.teamflow.backend.mapper.ConversationAttachmentMapper;
import com.teamflow.backend.mapper.ConversationMapper;
import com.teamflow.backend.mapper.ConversationMemberMapper;
import com.teamflow.backend.mapper.MessageAttachmentMapper;
import com.teamflow.backend.mapper.MessageAttachmentMapper.AttachmentRow;
import com.teamflow.backend.mapper.MessageMapper;
import com.teamflow.backend.mapper.MessageMapper.MessageRow;
import com.teamflow.backend.mapper.RecruitmentMapper;
import com.teamflow.backend.mapper.TeamMemberMapper;
import com.teamflow.backend.mapper.UserBlockMapper;
import com.teamflow.backend.mapper.UserMapper;
import com.teamflow.backend.service.ConversationService;
import com.teamflow.backend.vo.ConversationReadVO;
import com.teamflow.backend.vo.ConversationVO;
import com.teamflow.backend.vo.MessageAttachmentVO;
import com.teamflow.backend.vo.MessagePageVO;
import com.teamflow.backend.vo.MessageVO;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
public class ConversationServiceImpl implements ConversationService {
    private static final long MAX_MESSAGE_ATTACHMENT_BYTES = 30L * 1024 * 1024;
    private static final String TEXT = "TEXT";
    private static final String IMAGE_PLACEHOLDER = "[图片]";

    private final ConversationMapper conversationMapper;
    private final ConversationMemberMapper conversationMemberMapper;
    private final MessageMapper messageMapper;
    private final ConversationAttachmentMapper attachmentMapper;
    private final MessageAttachmentMapper messageAttachmentMapper;
    private final UserBlockMapper userBlockMapper;
    private final UserMapper userMapper;
    private final RecruitmentMapper recruitmentMapper;
    private final TeamMemberMapper teamMemberMapper;

    public ConversationServiceImpl(ConversationMapper conversationMapper,
                                   ConversationMemberMapper conversationMemberMapper,
                                   MessageMapper messageMapper,
                                   ConversationAttachmentMapper attachmentMapper,
                                   MessageAttachmentMapper messageAttachmentMapper,
                                   UserBlockMapper userBlockMapper,
                                   UserMapper userMapper,
                                   RecruitmentMapper recruitmentMapper,
                                   TeamMemberMapper teamMemberMapper) {
        this.conversationMapper = conversationMapper;
        this.conversationMemberMapper = conversationMemberMapper;
        this.messageMapper = messageMapper;
        this.attachmentMapper = attachmentMapper;
        this.messageAttachmentMapper = messageAttachmentMapper;
        this.userBlockMapper = userBlockMapper;
        this.userMapper = userMapper;
        this.recruitmentMapper = recruitmentMapper;
        this.teamMemberMapper = teamMemberMapper;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConversationVO> list() {
        return conversationMapper.selectForUser(CurrentUserContext.require());
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ConversationVO createPrivate(Long targetUserId) {
        Long userId = CurrentUserContext.require();
        if (userId.equals(targetUserId)) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "cannot create a private conversation with yourself");
        }
        User target = userMapper.selectById(targetUserId);
        if (target == null) {
            throw new BusinessException(ErrorCode.DATA_NOT_FOUND, "user not found");
        }
        if ("DISABLED".equals(target.getAccountStatus())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "cannot contact a disabled user");
        }
        ensureNotBlocked(userId, targetUserId);

        long low = Math.min(userId, targetUserId);
        long high = Math.max(userId, targetUserId);
        Conversation conversation = conversationMapper.selectDirect(low, high);
        if (conversation == null) {
            conversation = new Conversation();
            conversation.setType("DIRECT");
            conversation.setDirectUserLowId(low);
            conversation.setDirectUserHighId(high);
            conversation.setStatus("ACTIVE");
            try {
                conversationMapper.insert(conversation);
                insertMember(conversation.getId(), userId);
                insertMember(conversation.getId(), targetUserId);
            } catch (DuplicateKeyException exception) {
                conversation = conversationMapper.selectDirect(low, high);
                if (conversation == null) {
                    throw new BusinessException(ErrorCode.CONFLICT, "private conversation could not be created");
                }
            }
        }

        reactivateIfNeeded(conversation.getId(), userId);
        reactivateIfNeeded(conversation.getId(), targetUserId);
        ConversationVO result = conversationMapper.selectView(conversation.getId(), userId);
        if (result == null) {
            throw new BusinessException(ErrorCode.CONFLICT, "private conversation members are inconsistent");
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public MessagePageVO listMessages(Long conversationId, int page, int pageSize, Long afterMessageId) {
        validatePagination(page, pageSize);
        Long userId = CurrentUserContext.require();
        Conversation conversation = requireConversation(conversationId);
        requireActiveMember(conversation, userId, false);
        if (afterMessageId != null && messageMapper.countInConversation(conversationId, afterMessageId) == 0) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "afterMessageId does not belong to this conversation");
        }
        long offset = (long) (page - 1) * pageSize;
        List<MessageVO> records = toMessageViews(conversationId,
                messageMapper.selectPage(conversationId, afterMessageId, pageSize, offset));
        long total = afterMessageId == null
                ? messageMapper.countVisible(conversationId)
                : messageMapper.countVisibleAfter(conversationId, afterMessageId);
        ConversationMember member = conversationMemberMapper.select(conversationId, userId);
        long unreadCount = messageMapper.countUnread(conversationId, member.getLastReadMessageId());
        return new MessagePageVO(records, page, pageSize, total, offset + records.size() < total, unreadCount);
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public MessageVO sendMessage(Long conversationId, SendMessageRequest request) {
        Long userId = CurrentUserContext.require();
        Conversation conversation = requireConversationForUpdate(conversationId, request.sourceRecruitmentId());
        ConversationMember member = requireActiveMember(conversation, userId, true);
        if (!"ACTIVE".equals(conversation.getStatus())) {
            throw new BusinessException(ErrorCode.CONFLICT, "conversation is read-only");
        }
        if ("DIRECT".equals(conversation.getType())) {
            Long otherUserId = conversation.getDirectUserLowId().equals(userId)
                    ? conversation.getDirectUserHighId() : conversation.getDirectUserLowId();
            ensureNotBlocked(userId, otherUserId);
        }

        String clientMessageId = request.clientMessageId().trim();
        List<Long> attachmentIds = request.attachmentIds() == null ? List.of() : request.attachmentIds();
        if (new HashSet<>(attachmentIds).size() != attachmentIds.size()) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "attachment ids must be unique");
        }
        boolean hasText = !request.content().isBlank();
        if (!hasText && attachmentIds.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "message content is required without attachments");
        }
        String messageType = attachmentIds.isEmpty() ? TEXT : (hasText ? "MIXED" : "IMAGE");
        String content = hasText ? request.content() : IMAGE_PLACEHOLDER;
        Message existing = messageMapper.selectByClientId(conversationId, userId, clientMessageId);
        if (existing != null) {
            return replayMessage(existing, content, request.sourceRecruitmentId(), messageType, attachmentIds);
        }

        if (request.sourceRecruitmentId() != null) {
            Recruitment source = recruitmentMapper.selectById(request.sourceRecruitmentId());
            if (source == null || "DRAFT".equals(source.getStatus())) {
                throw new BusinessException(ErrorCode.DATA_NOT_FOUND, "source recruitment not found");
            }
        }
        List<ConversationAttachment> attachments = validateAttachments(conversationId, userId, attachmentIds);
        Message message = new Message();
        message.setConversationId(conversationId);
        message.setSenderId(member.getUserId());
        message.setClientMessageId(clientMessageId);
        message.setSourceRecruitmentId(request.sourceRecruitmentId());
        message.setContent(content);
        message.setMessageType(messageType);
        message.setStatus("VISIBLE");
        try {
            messageMapper.insert(message);
        } catch (DuplicateKeyException exception) {
            existing = messageMapper.selectByClientId(conversationId, userId, clientMessageId);
            if (existing == null) {
                throw new BusinessException(ErrorCode.CONFLICT, "message could not be created");
            }
            return replayMessage(existing, content, request.sourceRecruitmentId(), messageType, attachmentIds);
        }
        bindAttachments(message, attachments, attachmentIds);
        return selectMessageView(conversationId, message.getId());
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ConversationReadVO markRead(Long conversationId, MarkConversationReadRequest request) {
        Long userId = CurrentUserContext.require();
        Conversation conversation = requireConversationForUpdate(conversationId);
        ConversationMember member = requireActiveMember(conversation, userId, true);
        Long messageId = request.resolvedMessageId();
        if (messageId == null) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "lastReadMessageId is required");
        }
        if (messageMapper.countInConversation(conversationId, messageId) == 0) {
            throw new BusinessException(ErrorCode.DATA_NOT_FOUND, "message not found in conversation");
        }
        conversationMemberMapper.advanceRead(conversationId, userId, messageId);
        Long currentRead = member.getLastReadMessageId() == null || messageId > member.getLastReadMessageId()
                ? messageId : member.getLastReadMessageId();
        return new ConversationReadVO(conversationId, currentRead,
                messageMapper.countUnread(conversationId, currentRead));
    }

    private Conversation requireConversationForUpdate(Long conversationId) {
        return requireConversationForUpdate(conversationId, null);
    }

    private Conversation requireConversationForUpdate(Long conversationId, Long sourceRecruitmentId) {
        Conversation current = requireConversation(conversationId);
        if ("TEAM".equals(current.getType())) {
            List<Long> recruitmentIds = java.util.stream.Stream.of(current.getRecruitmentId(), sourceRecruitmentId)
                    .filter(java.util.Objects::nonNull)
                    .distinct()
                    .sorted()
                    .toList();
            for (Long recruitmentId : recruitmentIds) {
                // Keep lock ordering, but validate an optional source only after checking for a replay.
                if (recruitmentMapper.selectForUpdate(recruitmentId) == null
                        && recruitmentId.equals(current.getRecruitmentId())) {
                    throw new BusinessException(ErrorCode.DATA_NOT_FOUND, "recruitment not found");
                }
            }
        }
        Conversation conversation = conversationMapper.selectForUpdate(conversationId);
        if (conversation == null) {
            throw new BusinessException(ErrorCode.DATA_NOT_FOUND, "conversation not found");
        }
        return conversation;
    }

    private Conversation requireConversation(Long conversationId) {
        Conversation conversation = conversationMapper.selectConversation(conversationId);
        if (conversation == null) {
            throw new BusinessException(ErrorCode.DATA_NOT_FOUND, "conversation not found");
        }
        return conversation;
    }

    private ConversationMember requireActiveMember(Conversation conversation, Long userId, boolean forUpdate) {
        Long conversationId = conversation.getId();
        ConversationMember member = forUpdate
                ? conversationMemberMapper.selectForUpdate(conversationId, userId)
                : conversationMemberMapper.select(conversationId, userId);
        if (member == null || !"ACTIVE".equals(member.getStatus())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "only active conversation members can access messages");
        }
        if ("TEAM".equals(conversation.getType())) {
            TeamMember teamMember = teamMemberMapper.selectByRecruitmentAndUser(
                    conversation.getRecruitmentId(), userId);
            if (teamMember == null || !"ACTIVE".equals(teamMember.getStatus())) {
                throw new BusinessException(ErrorCode.FORBIDDEN, "only active team members can access team messages");
            }
        }
        return member;
    }

    private void ensureNotBlocked(Long firstUserId, Long secondUserId) {
        if (userBlockMapper.countBetween(firstUserId, secondUserId) > 0) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "private conversation is blocked");
        }
    }

    private void insertMember(Long conversationId, Long userId) {
        ConversationMember member = new ConversationMember();
        member.setConversationId(conversationId);
        member.setUserId(userId);
        member.setStatus("ACTIVE");
        conversationMemberMapper.insert(member);
    }

    private void reactivateIfNeeded(Long conversationId, Long userId) {
        ConversationMember member = conversationMemberMapper.select(conversationId, userId);
        if (member != null && !"ACTIVE".equals(member.getStatus())) {
            conversationMemberMapper.reactivate(conversationId, userId);
        }
    }

    private MessageVO replayMessage(Message existing, String content, Long sourceRecruitmentId,
                                    String messageType, List<Long> attachmentIds) {
        if (!Objects.equals(existing.getContent(), content)
                || !Objects.equals(existing.getSourceRecruitmentId(), sourceRecruitmentId)
                || !Objects.equals(existing.getMessageType(), messageType)) {
            throw new BusinessException(ErrorCode.CONFLICT, "client message id was already used with different content");
        }
        MessageVO view = selectMessageView(existing.getConversationId(), existing.getId());
        List<Long> existingAttachmentIds = view.attachments().stream().map(MessageAttachmentVO::id).toList();
        if (!existingAttachmentIds.equals(attachmentIds)) {
            throw new BusinessException(ErrorCode.CONFLICT, "client message id was already used with different attachments");
        }
        return view;
    }

    private List<ConversationAttachment> validateAttachments(Long conversationId, Long userId, List<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        List<ConversationAttachment> attachments = attachmentMapper.selectByIds(ids);
        if (attachments.size() != ids.size() || attachments.stream().anyMatch(attachment ->
                !conversationId.equals(attachment.getConversationId()) || !userId.equals(attachment.getUploaderId()))) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "invalid attachment for this conversation");
        }
        if (attachments.stream().anyMatch(attachment -> !"UPLOADED".equals(attachment.getStatus()))) {
            throw new BusinessException(ErrorCode.CONFLICT, "attachment is no longer available to send");
        }
        if (attachments.stream().mapToLong(ConversationAttachment::getSizeBytes).sum() > MAX_MESSAGE_ATTACHMENT_BYTES) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "message attachments exceed 30 MiB");
        }
        return attachments;
    }

    private void bindAttachments(Message message, List<ConversationAttachment> attachments, List<Long> ids) {
        Long conversationId = message.getConversationId();
        // Claim rows before linking them, in the same age order used by cleanup.
        List<ConversationAttachment> byAge = attachments.stream()
                .sorted(Comparator.comparing(ConversationAttachment::getCreatedAt)
                        .thenComparing(ConversationAttachment::getId))
                .toList();
        for (ConversationAttachment attachment : byAge) {
            if (attachmentMapper.markAttached(attachment.getId(), conversationId, message.getSenderId()) != 1) {
                throw new BusinessException(ErrorCode.CONFLICT, "attachment is no longer available to send");
            }
        }
        try {
            for (int position = 0; position < ids.size(); position++) {
                messageAttachmentMapper.insert(conversationId, message.getId(), ids.get(position), position);
            }
        } catch (DuplicateKeyException exception) {
            throw new BusinessException(ErrorCode.CONFLICT, "attachment was already used in a message");
        }
    }

    private MessageVO selectMessageView(Long conversationId, Long messageId) {
        return toMessageViews(conversationId, List.of(messageMapper.selectView(conversationId, messageId))).get(0);
    }

    private List<MessageVO> toMessageViews(Long conversationId, List<MessageRow> rows) {
        List<Long> imageMessageIds = rows.stream().filter(row -> !TEXT.equals(row.messageType()))
                .map(MessageRow::id).toList();
        Map<Long, List<MessageAttachmentVO>> attachmentsByMessage = imageMessageIds.isEmpty()
                ? Map.of()
                : messageAttachmentMapper.selectForMessages(conversationId, imageMessageIds).stream()
                        .collect(Collectors.groupingBy(AttachmentRow::messageId,
                                Collectors.mapping(ConversationServiceImpl::toAttachmentView, Collectors.toList())));
        return rows.stream().map(row -> new MessageVO(
                row.id(), row.conversationId(), row.senderId(), row.senderDisplayName(), row.clientMessageId(),
                row.sourceRecruitmentId(), row.content(), row.status(), row.createdAt(), row.messageType(),
                attachmentsByMessage.getOrDefault(row.id(), List.of())
        )).toList();
    }

    private static MessageAttachmentVO toAttachmentView(AttachmentRow row) {
        return new MessageAttachmentVO(row.id(), row.originalName(), row.contentType(), row.sizeBytes(),
                row.width(), row.height(), "/api/conversation-attachments/" + row.id() + "/content");
    }

    private void validatePagination(int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "invalid message pagination");
        }
    }
}
