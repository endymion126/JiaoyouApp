package com.jiaoyou.emotion.chat;

import com.jiaoyou.emotion.chat.ChatModels.ChatMessageResponse;
import com.jiaoyou.emotion.chat.ChatModels.ChatDailyHistoryResponse;
import com.jiaoyou.emotion.chat.ChatModels.DeleteDailyHistoryResponse;
import com.jiaoyou.emotion.chat.ChatModels.ChatSessionResponse;
import com.jiaoyou.emotion.chat.ChatModels.CreateSessionRequest;
import com.jiaoyou.emotion.chat.ChatModels.SendMessageRequest;
import com.jiaoyou.emotion.llm.LlmGateway;
import com.jiaoyou.emotion.llm.LlmGateway.ChatContext;
import com.jiaoyou.emotion.llm.LlmGateway.LlmResult;
import com.jiaoyou.emotion.llm.LlmGateway.MemoryCandidate;
import com.jiaoyou.emotion.llm.LlmGateway.MemoryExtractionContext;
import com.jiaoyou.emotion.llm.LlmGateway.SummaryContext;
import com.jiaoyou.emotion.memory.UserMemoryEntity;
import com.jiaoyou.emotion.memory.UserMemoryRepository;
import com.jiaoyou.emotion.memory.UserMemoryService;
import java.util.Collections;
import java.util.List;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class ChatPersistenceTest {
  private static final Long TEST_USER_ID = 1L;

  @Autowired
  private ChatService chatService;

  @Autowired
  private ChatMessageRepository messageRepository;

  @Autowired
  private UserMemoryRepository userMemoryRepository;

  @Autowired
  private UserMemoryService userMemoryService;

  @Test
  void sendMessagePersistsUserAndAssistantMessages() {
    ChatSessionResponse session = chatService.createSession(TEST_USER_ID, new CreateSessionRequest("测试对话", "APP"));

    ChatMessageResponse response = chatService.sendMessage(TEST_USER_ID, session.getId(), new SendMessageRequest("今天有点累", "APP"));

    List<ChatMessageEntity> messages = messageRepository.findBySessionIdOrderByCreatedAtAsc(session.getId());
    assertThat(messages).hasSize(2);
    assertThat(messages.get(0).getRole()).isEqualTo("USER");
    assertThat(messages.get(0).getContent()).isEqualTo("今天有点累");
    assertThat(messages.get(1).getRole()).isEqualTo("ASSISTANT");
    assertThat(messages.get(1).getContent()).isEqualTo(response.getContent());
    assertThat(response.getSessionId()).isEqualTo(session.getId());
    assertThat(response.getUserMessageId()).isEqualTo(messages.get(0).getId());
    assertThat(response.getMessageId()).isEqualTo(messages.get(1).getId());
  }

  @Test
  void summarizesConversationEveryFiveMessages() {
    ChatSessionResponse session = chatService.createSession(TEST_USER_ID, new CreateSessionRequest("摘要测试", "APP"));

    chatService.sendMessage(TEST_USER_ID, session.getId(), new SendMessageRequest("第一句", "APP"));
    chatService.sendMessage(TEST_USER_ID, session.getId(), new SendMessageRequest("第二句", "APP"));
    chatService.sendMessage(TEST_USER_ID, session.getId(), new SendMessageRequest("第三句", "APP"));

    ChatSessionEntity savedSession = sessionRepository.findById(session.getId()).get();
    assertThat(savedSession.getMemorySummary()).isEqualTo("摘要消息数=5");
    assertThat(savedSession.getSummarizedMessageCount()).isEqualTo(5);
    assertThat(messageRepository.findBySessionIdOrderByCreatedAtAsc(session.getId())).hasSize(6);
  }

  @Test
  void extractsLongTermUserMemoriesAfterSummaryRefresh() {
    ChatSessionResponse session = chatService.createSession(TEST_USER_ID, new CreateSessionRequest("记忆测试", "APP"));

    chatService.sendMessage(TEST_USER_ID, session.getId(), new SendMessageRequest("我喜欢你先安慰我，不要一上来讲道理", "APP"));
    chatService.sendMessage(TEST_USER_ID, session.getId(), new SendMessageRequest("我最近总是因为领导评价感到烦", "APP"));
    chatService.sendMessage(TEST_USER_ID, session.getId(), new SendMessageRequest("晚上一个人的时候更容易想很多", "APP"));
    userMemoryService.extractMemories(TEST_USER_ID, session.getId());

    List<UserMemoryEntity> memories = userMemoryRepository.findByUserIdAndStatusOrderByUpdatedAtDesc(TEST_USER_ID, "ACTIVE");
    assertThat(memories).extracting("memoryKey").contains("communication_preference");
    assertThat(userMemoryService.buildMemoryProfile(TEST_USER_ID)).contains("先被安慰");
  }

  @Test
  void dailyHistoryCanBeViewedAndDeleted() {
    ChatSessionResponse session = chatService.createSession(TEST_USER_ID, new CreateSessionRequest("隐私测试", "APP"));
    chatService.sendMessage(TEST_USER_ID, session.getId(), new SendMessageRequest("今天想查历史", "APP"));

    ChatDailyHistoryResponse history = chatService.getDailyHistory(TEST_USER_ID, LocalDate.now());

    assertThat(history.getMessageCount()).isGreaterThanOrEqualTo(2);
    assertThat(history.getMessages()).extracting("sessionId").contains(session.getId());

    DeleteDailyHistoryResponse deleted = chatService.deleteDailyHistory(TEST_USER_ID, LocalDate.now());

    assertThat(deleted.getDeletedCount()).isGreaterThanOrEqualTo(2);
    assertThat(chatService.getDailyHistory(TEST_USER_ID, LocalDate.now()).getMessageCount()).isEqualTo(0);
  }

  @Autowired
  private ChatSessionRepository sessionRepository;

  @TestConfiguration
  static class FakeLlmConfiguration {
    @Bean
    @Primary
    LlmGateway fakeLlmGateway() {
      return new LlmGateway() {
        @Override
        public LlmResult chat(String userMessage) {
          return new LlmResult("收到：" + userMessage, "comforting", Collections.singletonList("测试"), "继续说");
        }

        @Override
        public LlmResult chat(ChatContext context) {
          return chat(context.getUserMessage());
        }

        @Override
        public String summarize(SummaryContext context) {
          return "摘要消息数=" + context.getMessages().size();
        }

        @Override
        public List<MemoryCandidate> extractMemories(MemoryExtractionContext context) {
          return Collections.singletonList(new MemoryCandidate(
              "STYLE",
              "communication_preference",
              "用户喜欢先被安慰，不喜欢一上来讲道理。",
              Integer.valueOf(80),
              "我喜欢你先安慰我，不要一上来讲道理",
              Boolean.TRUE));
        }

        @Override
        public LlmResult chatWithToolLoop(ChatContext context, List<ToolSpec> tools, ToolExecutor executor, int maxRounds) {
          return null;
        }

        @Override
        public LlmResult streamChat(ChatContext context, java.util.function.Consumer<String> onDelta, java.util.function.BooleanSupplier cancelled) {
          return chat(context);
        }

        @Override
        public LlmResult streamChat(ChatContext context, List<ToolSpec> tools, ToolExecutor executor, java.util.function.Consumer<String> onDelta, java.util.function.BooleanSupplier cancelled) {
          return chat(context);
        }
      };
    }
  }
}
