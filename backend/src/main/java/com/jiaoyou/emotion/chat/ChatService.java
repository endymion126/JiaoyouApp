package com.jiaoyou.emotion.chat;

import com.jiaoyou.emotion.chat.ChatModels.ChatMessageResponse;
import com.jiaoyou.emotion.chat.ChatModels.ChatMessageItemResponse;
import com.jiaoyou.emotion.chat.ChatModels.ChatDailyHistoryResponse;
import com.jiaoyou.emotion.chat.ChatModels.ChatSessionResponse;
import com.jiaoyou.emotion.chat.ChatModels.CreateSessionRequest;
import com.jiaoyou.emotion.chat.ChatModels.DeleteDailyHistoryResponse;
import com.jiaoyou.emotion.chat.ChatModels.SendMessageRequest;
import com.jiaoyou.emotion.llm.LlmGateway;
import com.jiaoyou.emotion.llm.LlmGateway.ChatContext;
import com.jiaoyou.emotion.llm.LlmGateway.ConversationMessage;
import com.jiaoyou.emotion.llm.LlmGateway.LlmResult;
import com.jiaoyou.emotion.llm.LlmGateway.SummaryContext;
import com.jiaoyou.emotion.memory.UserMemoryService;
import com.jiaoyou.emotion.safety.SafetyService;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ChatService {
  private static final String ACTIVE_STATUS = "ACTIVE";
  private static final String APP_SOURCE = "APP";
  private static final String DEVICE_SOURCE = "DEVICE";
 private static final int SUMMARY_INTERVAL = 5;
  private static final int MAX_HISTORY_TOKENS = 2000;
 private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Shanghai");
  private static final Logger log = LoggerFactory.getLogger(ChatService.class);

  private final ChatSessionRepository sessionRepository;
  private final ChatMessageRepository messageRepository;
  private final ChatPersistenceService chatPersistenceService;
  private final LlmGateway llmGateway;
  private final SafetyService safetyService;
  private final UserMemoryService userMemoryService;
  private final ChatService self;

  @Value("${chat.context.chat-history-count:4}")
  private int chatHistoryCount;
  @Value("${chat.context.chat-history-token-budget:1200}")
  private int chatHistoryTokenBudget;
  @Value("${chat.context.chat-memory-max-chars:600}")
  private int chatMemoryMaxChars;
  @Value("${chat.context.task-memory-max-chars:0}")
  private int taskMemoryMaxChars;

  public ChatService(
      ChatSessionRepository sessionRepository,
      ChatMessageRepository messageRepository,
      ChatPersistenceService chatPersistenceService,
      LlmGateway llmGateway,
      SafetyService safetyService,
      UserMemoryService userMemoryService,
      @Lazy ChatService self) {
    this.sessionRepository = sessionRepository;
    this.messageRepository = messageRepository;
    this.chatPersistenceService = chatPersistenceService;
    this.llmGateway = llmGateway;
    this.safetyService = safetyService;
    this.userMemoryService = userMemoryService;
    this.self = self;
  }

  @Transactional
  public ChatSessionResponse createSession(Long userId, CreateSessionRequest request) {
    Instant now = Instant.now();
    ChatSessionEntity session = new ChatSessionEntity();
    session.setUserId(userId);
    session.setTitle(resolveText(request != null ? request.getTitle() : null, "新的对话"));
    session.setSource(resolveText(request != null ? request.getSource() : null, APP_SOURCE));
    session.setDeviceId(request != null ? request.getDeviceId() : null);
    session.setStatus(ACTIVE_STATUS);
    session.setSummarizedMessageCount(0);
    session.setCreatedAt(now);
    session.setUpdatedAt(now);
    return toSessionResponse(sessionRepository.save(session));
  }

  @Transactional
  public ChatSessionResponse findOrCreateDeviceSession(Long userId, String deviceId) {
    ChatSessionEntity existing = sessionRepository.findFirstByUserIdAndSourceAndDeviceIdAndStatusOrderByIdDesc(
        userId, DEVICE_SOURCE, deviceId, ACTIVE_STATUS);
    if (existing != null) {
      return toSessionResponse(existing);
    }
    CreateSessionRequest request = new CreateSessionRequest();
    request.setTitle("设备语音聊天");
    request.setSource(DEVICE_SOURCE);
    request.setDeviceId(deviceId);
    return createSession(userId, request);
  }

  @Transactional(readOnly = true)
  public List<ChatSessionResponse> listSessions(Long userId) {
    return listSessions(userId, APP_SOURCE);
  }

  @Transactional(readOnly = true)
  public List<ChatSessionResponse> listSessions(Long userId, String source) {
    List<ChatSessionEntity> sessions = sessionRepository.findTop20ByUserIdAndSourceAndStatusOrderByUpdatedAtDesc(userId, source, ACTIVE_STATUS);
    List<ChatSessionResponse> responses = new ArrayList<ChatSessionResponse>();
    for (ChatSessionEntity session : sessions) {
      responses.add(toSessionResponse(session));
    }
    return responses;
  }

  @Transactional(readOnly = true)
  public List<ChatMessageItemResponse> listMessages(Long userId, Long sessionId) {
    ChatSessionEntity session = sessionRepository.findById(sessionId)
        .orElseThrow(() -> new IllegalArgumentException("对话不存在：" + sessionId));
    if (!userId.equals(session.getUserId())) {
      throw new IllegalArgumentException("对话不存在：" + sessionId);
    }
    return toMessageResponses(messageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId));
  }

  @Transactional(readOnly = true)
  public List<ChatMessageItemResponse> listDeviceMessages(Long userId, String deviceId, LocalDate date) {
    List<ChatSessionEntity> sessions = sessionRepository.findByUserIdAndSourceAndDeviceIdOrderByCreatedAtAsc(userId, DEVICE_SOURCE, deviceId);
    if (sessions.isEmpty()) {
      return Collections.emptyList();
    }
    List<Long> sessionIds = new ArrayList<Long>();
    for (ChatSessionEntity session : sessions) {
      sessionIds.add(session.getId());
    }
    List<ChatMessageEntity> messages;
    if (date != null) {
      messages = messageRepository.findBySessionIdInAndCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtAsc(
          sessionIds, startOfDay(date), startOfDay(date.plusDays(1)));
    } else {
      messages = messageRepository.findBySessionIdInOrderByCreatedAtAsc(sessionIds);
    }
    return toMessageResponses(messages);
  }

  @Transactional(readOnly = true)
  public ChatDailyHistoryResponse getDailyHistory(Long userId, LocalDate date) {
    return getDailyHistory(userId, date, APP_SOURCE);
  }

  @Transactional(readOnly = true)
  public ChatDailyHistoryResponse getDailyHistory(Long userId, LocalDate date, String source) {
    List<ChatMessageEntity> messages = messageRepository.findByUserIdAndCreatedAtBetweenAndSessionSource(
        userId,
        startOfDay(date),
        startOfDay(date.plusDays(1)),
        source);
    return new ChatDailyHistoryResponse(date.toString(), messages.size(), toMessageResponses(messages));
  }

  @Transactional
  public DeleteDailyHistoryResponse deleteDailyHistory(Long userId, LocalDate date) {
    return deleteDailyHistory(userId, date, APP_SOURCE);
  }

  @Transactional
  public DeleteDailyHistoryResponse deleteDailyHistory(Long userId, LocalDate date, String source) {
    int deletedCount = messageRepository.deleteByUserIdAndCreatedAtBetweenAndSessionSource(
        userId,
        startOfDay(date),
        startOfDay(date.plusDays(1)),
        source);
    return new DeleteDailyHistoryResponse(date.toString(), deletedCount);
  }

  @Transactional
  public ChatMessageResponse sendMessage(Long userId, Long sessionId, SendMessageRequest request) {
    ChatSessionEntity session = sessionRepository.findById(sessionId)
        .orElseThrow(() -> new IllegalArgumentException("对话不存在：" + sessionId));
    if (!userId.equals(session.getUserId())) {
      throw new IllegalArgumentException("对话不存在：" + sessionId);
    }

    Instant now = Instant.now();
    ChatMessageEntity userMessage = chatPersistenceService.saveMessage(session.getId(), session.getUserId(), "USER", request.getContent(), null, null, now);

    ChatMessageResponse response;
    if (safetyService.isHighRisk(request.getContent())) {
      ChatMessageEntity assistantMessage = chatPersistenceService.saveMessage(
          session.getId(),
          session.getUserId(),
          "ASSISTANT",
          safetyService.boundaryReply(),
          "alert",
          "高风险",
          Instant.now());
      response = new ChatMessageResponse(
          assistantMessage.getId(),
          userMessage.getId(),
          session.getId(),
          assistantMessage.getContent(),
          assistantMessage.getAvatarState(),
          Collections.singletonList("高风险"),
          "联系可信任的人或紧急联系人",
          "high");
    } else {
      LlmResult result = llmGateway.chat(new ChatContext(
          request.getContent(),
          session.getMemorySummary(),
          userMemoryService.buildMemoryProfile(session.getUserId()),
          recentContextMessages(session.getId())));
      ChatMessageEntity assistantMessage = chatPersistenceService.saveMessage(
          session.getId(),
          session.getUserId(),
          "ASSISTANT",
          result.getReply(),
          result.getAvatarState(),
          joinTags(result.getEmotionTags()),
          Instant.now());
      response = new ChatMessageResponse(
          assistantMessage.getId(),
          userMessage.getId(),
          session.getId(),
          assistantMessage.getContent(),
          assistantMessage.getAvatarState(),
          result.getEmotionTags(),
          result.getSuggestedAction(),
          "normal");
    }

    session.setUpdatedAt(Instant.now());
    boolean refreshedSummary = refreshMemorySummaryIfNeeded(session);
    sessionRepository.save(session);
    if (refreshedSummary) {
      userMemoryService.extractMemoriesAsync(session.getUserId(), session.getId());
    }
    return response;
  }

 public String streamSendMessage(Long userId, Long sessionId, String content,
     java.util.function.Consumer<String> onDelta, java.util.function.BooleanSupplier cancelled) {
   ChatSessionEntity session = sessionRepository.findById(sessionId)
       .orElseThrow(() -> new IllegalArgumentException("对话不存在：" + sessionId));
   if (!userId.equals(session.getUserId())) {
     throw new IllegalArgumentException("对话不存在：" + sessionId);
   }
   Instant now = Instant.now();
    chatPersistenceService.saveMessage(session.getId(), session.getUserId(), "USER", content, null, null, now);
   if (safetyService.isHighRisk(content)) {
      String reply = safetyService.boundaryReply();
      chatPersistenceService.saveMessageAsync(session.getId(), session.getUserId(), "ASSISTANT", reply, "alert", "高风险", Instant.now());
      if (onDelta != null) {
        onDelta.accept(reply);
      }
      session.setUpdatedAt(Instant.now());
      sessionRepository.save(session);
      return reply;
    }
    String intent = classifyIntent(content);
    boolean isTask = INTENT_TASK.equals(intent);
    ChatContext ctx = new ChatContext(content, session.getMemorySummary(),
        userMemoryService.buildMemoryProfile(session.getUserId(), isTask ? 12 : 20, isTask ? taskMemoryMaxChars : chatMemoryMaxChars),
        recentContextMessages(session.getId(), intent));
    ctx.setIntent(intent);
    LlmResult result = llmGateway.streamChat(ctx, onDelta, cancelled);
    String reply = result.getReply();
    if (reply == null || reply.trim().isEmpty()) {
      reply = "我在听，慢慢说。";
    }
    chatPersistenceService.saveMessageAsync(session.getId(), session.getUserId(), "ASSISTANT", reply,
        result.getAvatarState(), joinTags(result.getEmotionTags()), Instant.now());
    session.setUpdatedAt(Instant.now());
    sessionRepository.save(session);
    self.refreshSummaryAsync(session.getId());
    return reply;
  }

  public String streamSendMessageWithTools(Long userId, Long sessionId, String content,
      List<LlmGateway.ToolSpec> tools, LlmGateway.ToolExecutor executor,
      java.util.function.Consumer<String> onDelta, java.util.function.BooleanSupplier cancelled,
      String systemHint, String intent) {
    ChatSessionEntity session = sessionRepository.findById(sessionId)
        .orElseThrow(() -> new IllegalArgumentException("对话不存在：" + sessionId));
    if (!userId.equals(session.getUserId())) {
      throw new IllegalArgumentException("对话不存在：" + sessionId);
    }
   Instant now = Instant.now();
    chatPersistenceService.saveMessage(session.getId(), session.getUserId(), "USER", content, null, null, now);
   if (safetyService.isHighRisk(content)) {
     String reply = safetyService.boundaryReply();
     chatPersistenceService.saveMessageAsync(session.getId(), session.getUserId(), "ASSISTANT", reply, "alert", "高风险", Instant.now());
     if (onDelta != null) {
       onDelta.accept(reply);
     }
     session.setUpdatedAt(Instant.now());
     sessionRepository.save(session);
     return reply;
   }
   boolean isTask = INTENT_TASK.equals(intent);
   ChatContext ctx = new ChatContext(content, session.getMemorySummary(),
       userMemoryService.buildMemoryProfile(session.getUserId(), isTask ? 12 : 20, isTask ? taskMemoryMaxChars : chatMemoryMaxChars),
       recentContextMessages(session.getId(), intent));
  ctx.setIntent(intent);
  if (systemHint != null && !systemHint.isEmpty()) {
     ctx.setSystemPrompt(systemHint);
   }
    log.info("[CHAT_DEBUG] streamWithTools userText=[{}] intent={} history={} tools={} systemHint=[{}]",
        content, intent,
        ctx.getRecentMessages() != null ? ctx.getRecentMessages().size() : 0,
        tools != null ? tools.size() : 0,
        systemHint != null ? systemHint : "");
   LlmResult result;
    if (tools != null && !tools.isEmpty() && executor != null) {
      result = llmGateway.streamChat(ctx, tools, executor, onDelta, cancelled);
    } else {
      result = llmGateway.streamChat(ctx, onDelta, cancelled);
    }
    String reply = result.getReply();
    if (reply == null || reply.trim().isEmpty()) {
      reply = "我在听，慢慢说。";
    }
    chatPersistenceService.saveMessageAsync(session.getId(), session.getUserId(), "ASSISTANT", reply,
        result.getAvatarState(), joinTags(result.getEmotionTags()), Instant.now());
    session.setUpdatedAt(Instant.now());
    sessionRepository.save(session);
    self.refreshSummaryAsync(session.getId());
    return reply;
  }

  public ChatMessageResponse sendMessageWithTools(Long userId, Long sessionId, String content,
      List<LlmGateway.ToolSpec> tools, LlmGateway.ToolExecutor executor) {
    ChatSessionEntity session = sessionRepository.findById(sessionId)
        .orElseThrow(() -> new IllegalArgumentException("对话不存在：" + sessionId));
    if (!userId.equals(session.getUserId())) {
      throw new IllegalArgumentException("对话不存在：" + sessionId);
    }

    Instant now = Instant.now();
    ChatMessageEntity userMessage = chatPersistenceService.saveMessage(
        session.getId(), session.getUserId(), "USER", content, null, null, now);

    if (safetyService.isHighRisk(content)) {
      ChatMessageEntity assistantMessage = chatPersistenceService.saveMessage(
          session.getId(), session.getUserId(), "ASSISTANT", safetyService.boundaryReply(), "alert", "高风险", Instant.now());
      return new ChatMessageResponse(
          assistantMessage.getId(), userMessage.getId(), session.getId(),
          assistantMessage.getContent(), assistantMessage.getAvatarState(),
          Collections.singletonList("高风险"), "联系可信任的人或紧急联系人", "high");
    }

    ChatContext ctx = new ChatContext(content, session.getMemorySummary(),
        userMemoryService.buildMemoryProfile(session.getUserId()), recentContextMessages(session.getId()));
    LlmResult result;
    if (tools != null && !tools.isEmpty() && executor != null) {
      result = llmGateway.chatWithToolLoop(ctx, tools, executor, 3);
    } else {
      result = llmGateway.chat(ctx);
    }
    ChatMessageEntity assistantMessage = chatPersistenceService.saveMessage(
        session.getId(), session.getUserId(), "ASSISTANT", result.getReply(),
        result.getAvatarState(), joinTags(result.getEmotionTags()), Instant.now());
    ChatMessageResponse response = new ChatMessageResponse(
        assistantMessage.getId(), userMessage.getId(), session.getId(),
        assistantMessage.getContent(), assistantMessage.getAvatarState(),
        result.getEmotionTags(), result.getSuggestedAction(), "normal");

    session.setUpdatedAt(Instant.now());
    sessionRepository.save(session);
    return response;
  }

 public static final String INTENT_TASK = "TASK";
 public static final String INTENT_CHAT = "CHAT";

 public String classifyIntent(String userText) {
   if (userText == null || userText.trim().isEmpty()) {
     return INTENT_CHAT;
   }
   String text = userText.toLowerCase();
   if (containsAny(text,
     "走", "跑", "跳", "转", "摇", "弯", "蹲", "停", "机器人", "动一", "动两", "动动",
     "拍照", "照片", "相机", "音量", "亮度", "屏幕", "主题", "电池", "状态", "设备",
     "控制", "动作", "跳舞", "前进", "后退", "挥手", "摆", "站", "声音", "大声", "小声",
     "走两", "走一", "动下", "转一", "跳一", "otto", "向前", "向后", "向左", "向右",
     "提醒", "留言", "消息", "播报",
     "你能做什么", "什么功能", "有哪些功能", "有什么功能", "能力")) {
     return INTENT_TASK;
   }
   return INTENT_CHAT;
 }

 private static boolean containsAny(String text, String... keywords) {
   for (String kw : keywords) {
     if (text.contains(kw)) return true;
   }
   return false;
 }

private List<ConversationMessage> recentContextMessages(Long sessionId, String intent) {
   boolean isTask = "TASK".equals(intent);
   int maxMessages = isTask ? 1 : chatHistoryCount;
   int tokenBudget = isTask ? MAX_HISTORY_TOKENS : chatHistoryTokenBudget;
   List<ChatMessageEntity> recentMessages = messageRepository.findTop10BySessionIdOrderByCreatedAtDesc(sessionId);
   Collections.sort(recentMessages, Comparator.comparing(ChatMessageEntity::getCreatedAt));
   List<ConversationMessage> context = new ArrayList<ConversationMessage>();
   for (int i = recentMessages.size() - 1; i >= 0 && context.size() < maxMessages; i--) {
     ChatMessageEntity message = recentMessages.get(i);
     String msgContent = message.getContent();
     int tokens = estimateTextTokens(msgContent);
     if (context.size() >= 2 && tokens > tokenBudget) {
       log.info("[CHAT_DEBUG] history_token_budget_reached sessionId={} included={} budget_remaining={}", sessionId, context.size(), tokenBudget);
       break;
     }
     tokenBudget -= tokens;
     context.add(0, new ConversationMessage(message.getRole(), msgContent));
   }
   log.info("[CHAT_DEBUG] recent_context sessionId={} intent={} included={} max={}", sessionId, intent, context.size(), maxMessages);
   return context;
 }

 private List<ConversationMessage> recentContextMessages(Long sessionId) {
   return recentContextMessages(sessionId, "TASK");
 }

 private static int estimateTextTokens(String text) {
   if (text == null || text.isEmpty()) {
     return 0;
   }
   int cjk = 0;
   int other = 0;
   for (int i = 0; i < text.length(); ) {
     int cp = text.codePointAt(i);
     int len = Character.charCount(cp);
     if ((cp >= 0x4E00 && cp <= 0x9FFF) || (cp >= 0x3400 && cp <= 0x4DBF) || (cp >= 0x3000 && cp <= 0x30FF)) {
       cjk++;
     } else {
       other++;
     }
     i += len;
   }
   return (int) Math.ceil(cjk * 1.5 + other * 0.4);
 }

  private List<ChatMessageItemResponse> toMessageResponses(List<ChatMessageEntity> messages) {
    List<ChatMessageItemResponse> responses = new ArrayList<ChatMessageItemResponse>();
    for (ChatMessageEntity message : messages) {
      responses.add(new ChatMessageItemResponse(
          message.getId(),
          message.getSessionId(),
          message.getRole(),
          message.getContent(),
          message.getAvatarState(),
          message.getEmotionTags(),
          message.getCreatedAt()));
    }
    return responses;
  }

  private Instant startOfDay(LocalDate date) {
    return date.atStartOfDay(DEFAULT_ZONE).toInstant();
  }

  @Async
  @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
  public void refreshSummaryAsync(Long sessionId) {
    try {
      ChatSessionEntity session = sessionRepository.findById(sessionId).orElse(null);
      if (session == null) {
        return;
      }
      boolean refreshed = refreshMemorySummaryIfNeeded(session);
      sessionRepository.save(session);
      if (refreshed) {
        userMemoryService.extractMemoriesAsync(session.getUserId(), session.getId());
      }
    } catch (Exception ex) {
      log.warn("summary_refresh_async_failed sessionId={} error={}", sessionId, ex.getMessage());
    }
  }

  private boolean refreshMemorySummaryIfNeeded(ChatSessionEntity session) {
    List<ChatMessageEntity> allMessages = messageRepository.findBySessionIdOrderByCreatedAtAsc(session.getId());
    int summarizedCount = session.getSummarizedMessageCount() == null ? 0 : session.getSummarizedMessageCount();
    int unsummarizedCount = allMessages.size() - summarizedCount;
    if (unsummarizedCount < SUMMARY_INTERVAL) {
      return false;
    }
    int summaryEndIndex = summarizedCount + (unsummarizedCount / SUMMARY_INTERVAL) * SUMMARY_INTERVAL;
    List<ConversationMessage> messagesToSummarize = new ArrayList<ConversationMessage>();
    for (int index = summarizedCount; index < summaryEndIndex; index++) {
      ChatMessageEntity message = allMessages.get(index);
      messagesToSummarize.add(new ConversationMessage(message.getRole(), message.getContent()));
    }
    String summary = llmGateway.summarize(new SummaryContext(session.getMemorySummary(), messagesToSummarize));
    session.setMemorySummary(summary);
    session.setSummarizedMessageCount(summaryEndIndex);
    return true;
  }

  private ChatSessionResponse toSessionResponse(ChatSessionEntity session) {
    ChatSessionResponse response = new ChatSessionResponse(session.getId(), session.getTitle(), session.getSource(), session.getCreatedAt());
    response.setDeviceId(session.getDeviceId());
    return response;
  }

  private String resolveText(String value, String fallback) {
    if (value == null || value.trim().isEmpty()) {
      return fallback;
    }
    return value.trim();
  }

  private String joinTags(List<String> tags) {
    if (tags == null || tags.isEmpty()) {
      return null;
    }
    return String.join(",", tags);
  }
}
