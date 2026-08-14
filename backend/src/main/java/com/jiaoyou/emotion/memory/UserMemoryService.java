package com.jiaoyou.emotion.memory;

import com.jiaoyou.emotion.chat.ChatMessageEntity;
import com.jiaoyou.emotion.chat.ChatMessageRepository;
import com.jiaoyou.emotion.llm.LlmGateway;
import com.jiaoyou.emotion.llm.LlmGateway.ConversationMessage;
import com.jiaoyou.emotion.llm.LlmGateway.MemoryCandidate;
import com.jiaoyou.emotion.llm.LlmGateway.MemoryExtractionContext;
import com.jiaoyou.emotion.memory.UserMemoryModels.UserMemoryListResponse;
import com.jiaoyou.emotion.memory.UserMemoryModels.UserMemoryResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class UserMemoryService {
  private static final Logger log = LoggerFactory.getLogger(UserMemoryService.class);
  private static final String ACTIVE_STATUS = "ACTIVE";
  private static final String DELETED_STATUS = "DELETED";
  private static final int MIN_CONFIDENCE = 55;
  private static final Set<String> ALLOWED_TYPES = new HashSet<String>(Arrays.asList(
      "PERSONALITY", "STYLE", "LIFE", "TRIGGER", "COMFORT_METHOD", "BOUNDARY", "GENERAL"));

  private final UserMemoryRepository memoryRepository;
  private final ChatMessageRepository messageRepository;
  private final LlmGateway llmGateway;

  public UserMemoryService(UserMemoryRepository memoryRepository, ChatMessageRepository messageRepository, LlmGateway llmGateway) {
    this.memoryRepository = memoryRepository;
    this.messageRepository = messageRepository;
    this.llmGateway = llmGateway;
  }

  @Transactional(readOnly = true)
 public String buildMemoryProfile(Long userId) {
   return buildMemoryProfile(userId, 12, 1200);
 }

 public String buildMemoryProfile(Long userId, int maxCount, int maxLength) {
   List<UserMemoryEntity> memories = memoryRepository.findByUserIdAndStatusOrderByUpdatedAtDesc(userId, ACTIVE_STATUS);
   if (memories.isEmpty()) {
     return null;
   }
   StringBuilder builder = new StringBuilder();
   int count = 0;
   for (UserMemoryEntity memory : memories) {
     if (!StringUtils.hasText(memory.getMemoryValue())) {
       continue;
     }
     if (count > 0) {
       builder.append("；");
     }
     builder.append(memory.getMemoryType()).append("/").append(memory.getMemoryKey()).append("：").append(memory.getMemoryValue());
     count++;
     if (count >= maxCount || builder.length() > maxLength) {
       break;
     }
   }
   return builder.toString();
 }

  @Transactional(readOnly = true)
  public UserMemoryListResponse listMemories(Long userId) {
    List<UserMemoryEntity> memories = memoryRepository.findByUserIdAndStatusOrderByUpdatedAtDesc(userId, ACTIVE_STATUS);
    List<UserMemoryResponse> responses = new ArrayList<UserMemoryResponse>();
    for (UserMemoryEntity memory : memories) {
      responses.add(toResponse(memory));
    }
    return new UserMemoryListResponse(true, responses);
  }

  @Transactional
  public long deleteMemory(Long userId, Long memoryId) {
    Optional<UserMemoryEntity> optional = memoryRepository.findByIdAndUserIdAndStatus(memoryId, userId, ACTIVE_STATUS);
    if (!optional.isPresent()) {
      return 0L;
    }
    UserMemoryEntity memory = optional.get();
    memory.setStatus(DELETED_STATUS);
    memory.setUpdatedAt(Instant.now());
    memoryRepository.save(memory);
    return 1L;
  }

  @Transactional
  public long deleteAllMemories(Long userId) {
    List<UserMemoryEntity> memories = memoryRepository.findByUserIdAndStatusOrderByUpdatedAtDesc(userId, ACTIVE_STATUS);
    Instant now = Instant.now();
    for (UserMemoryEntity memory : memories) {
      memory.setStatus(DELETED_STATUS);
      memory.setUpdatedAt(now);
    }
    memoryRepository.saveAll(memories);
    return memories.size();
  }

  @Async
  public CompletableFuture<Void> extractMemoriesAsync(Long userId, Long sessionId) {
    try {
      extractMemories(userId, sessionId);
    } catch (Exception ex) {
      log.warn("user_memory_extract_failed userId={} sessionId={} error={}", userId, sessionId, ex.getMessage());
    }
    return CompletableFuture.completedFuture(null);
  }

  @Transactional
  public synchronized void extractMemories(Long userId, Long sessionId) {
    List<ChatMessageEntity> recent = messageRepository.findTop10BySessionIdOrderByCreatedAtDesc(sessionId);
    if (recent.isEmpty()) {
      return;
    }
    List<ConversationMessage> messages = new ArrayList<ConversationMessage>();
    List<Long> sourceIds = new ArrayList<Long>();
    for (int index = recent.size() - 1; index >= 0; index--) {
      ChatMessageEntity message = recent.get(index);
      messages.add(new ConversationMessage(message.getRole(), message.getContent()));
      sourceIds.add(message.getId());
    }
    List<MemoryCandidate> existing = existingAsCandidates(userId);
    List<MemoryCandidate> candidates = llmGateway.extractMemories(new MemoryExtractionContext(messages, existing));
    mergeCandidates(userId, sessionId, joinIds(sourceIds), candidates);
  }

  private void mergeCandidates(Long userId, Long sessionId, String sourceMessageIds, List<MemoryCandidate> candidates) {
    if (candidates == null || candidates.isEmpty()) {
      return;
    }
    Instant now = Instant.now();
    for (MemoryCandidate candidate : candidates) {
      if (!shouldSave(candidate)) {
        continue;
      }
      String type = normalizeType(candidate.getMemoryType());
      String key = normalizeKey(candidate.getMemoryKey());
      Optional<UserMemoryEntity> optional = memoryRepository.findByUserIdAndMemoryTypeAndMemoryKeyAndStatus(userId, type, key, ACTIVE_STATUS);
      UserMemoryEntity memory = optional.orElseGet(UserMemoryEntity::new);
      if (!optional.isPresent()) {
        memory.setUserId(userId);
        memory.setMemoryType(type);
        memory.setMemoryKey(key);
        memory.setCreatedAt(now);
        memory.setStatus(ACTIVE_STATUS);
      }
      memory.setMemoryValue(limit(candidate.getMemoryValue(), 500));
      memory.setConfidence(clampConfidence(candidate.getConfidence()));
      memory.setSourceSessionId(sessionId);
      memory.setSourceMessageIds(sourceMessageIds);
      memory.setLastObservedAt(now);
      memory.setUpdatedAt(now);
      memoryRepository.save(memory);
    }
  }

  private boolean shouldSave(MemoryCandidate candidate) {
    if (candidate == null || !Boolean.TRUE.equals(candidate.getShouldSave())) {
      return false;
    }
    if (!StringUtils.hasText(candidate.getMemoryValue()) || !StringUtils.hasText(candidate.getMemoryKey())) {
      return false;
    }
    if (clampConfidence(candidate.getConfidence()).intValue() < MIN_CONFIDENCE) {
      return false;
    }
    return !containsBlockedSensitive(candidate.getMemoryValue());
  }

  private boolean containsBlockedSensitive(String value) {
    return value.contains("用药") || value.contains("药物") || value.contains("诊断") || value.contains("疾病")
        || value.contains("身份证") || value.contains("手机号") || value.contains("详细住址");
  }

  private List<MemoryCandidate> existingAsCandidates(Long userId) {
    List<UserMemoryEntity> memories = memoryRepository.findByUserIdAndStatusOrderByUpdatedAtDesc(userId, ACTIVE_STATUS);
    List<MemoryCandidate> candidates = new ArrayList<MemoryCandidate>();
    for (UserMemoryEntity memory : memories) {
      candidates.add(new MemoryCandidate(memory.getMemoryType(), memory.getMemoryKey(), memory.getMemoryValue(), memory.getConfidence(), null, Boolean.TRUE));
    }
    return candidates;
  }

  private String normalizeType(String type) {
    String normalized = StringUtils.hasText(type) ? type.trim().toUpperCase() : "GENERAL";
    return ALLOWED_TYPES.contains(normalized) ? normalized : "GENERAL";
  }

  private String normalizeKey(String key) {
    String normalized = key == null ? "general" : key.trim().toLowerCase().replaceAll("[^a-z0-9_\\-]", "_");
    if (!StringUtils.hasText(normalized)) {
      return "general";
    }
    return limit(normalized, 80);
  }

  private Integer clampConfidence(Integer confidence) {
    int value = confidence == null ? 60 : confidence.intValue();
    if (value < 0) return Integer.valueOf(0);
    if (value > 100) return Integer.valueOf(100);
    return Integer.valueOf(value);
  }

  private String joinIds(List<Long> ids) {
    StringBuilder builder = new StringBuilder();
    for (Long id : ids) {
      if (builder.length() > 0) {
        builder.append(',');
      }
      builder.append(id);
    }
    return builder.toString();
  }

  private String limit(String value, int maxLength) {
    if (value == null || value.length() <= maxLength) {
      return value;
    }
    return value.substring(0, maxLength);
  }

  private UserMemoryResponse toResponse(UserMemoryEntity memory) {
    return new UserMemoryResponse(
        memory.getId(),
        memory.getMemoryType(),
        memory.getMemoryKey(),
        memory.getMemoryValue(),
        memory.getConfidence(),
        memory.getSourceSessionId(),
        memory.getSourceMessageIds(),
        memory.getLastObservedAt(),
        memory.getUpdatedAt());
  }
}
