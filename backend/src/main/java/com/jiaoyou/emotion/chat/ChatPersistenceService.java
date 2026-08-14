package com.jiaoyou.emotion.chat;

import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.scheduling.annotation.Async;

@Service
public class ChatPersistenceService {
  private static final Logger log = LoggerFactory.getLogger(ChatPersistenceService.class);

  private final ChatMessageRepository messageRepository;

  public ChatPersistenceService(ChatMessageRepository messageRepository) {
    this.messageRepository = messageRepository;
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public ChatMessageEntity saveMessage(Long sessionId, Long userId, String role, String content, String avatarState, String emotionTags, Instant createdAt) {
    return doSaveMessage(sessionId, userId, role, content, avatarState, emotionTags, createdAt);
  }

  @Async
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void saveMessageAsync(Long sessionId, Long userId, String role, String content, String avatarState, String emotionTags, Instant createdAt) {
    doSaveMessage(sessionId, userId, role, content, avatarState, emotionTags, createdAt);
  }

  private ChatMessageEntity doSaveMessage(Long sessionId, Long userId, String role, String content, String avatarState, String emotionTags, Instant createdAt) {
    ChatMessageEntity message = new ChatMessageEntity();
    message.setSessionId(sessionId);
    message.setUserId(userId);
    message.setRole(role);
    message.setContent(content);
    message.setAvatarState(avatarState);
    message.setEmotionTags(emotionTags);
    message.setCreatedAt(createdAt);
    ChatMessageEntity saved = messageRepository.saveAndFlush(message);
    log.info("chat_message_saved id={} sessionId={} userId={} role={}", saved.getId(), saved.getSessionId(), saved.getUserId(), saved.getRole());
    return saved;
  }
}
