package com.jiaoyou.emotion.llm;

import java.util.Collections;
import java.util.List;
import java.util.Map;

public interface LlmGateway {
  LlmResult chat(String userMessage);

  LlmResult chat(ChatContext context);

  String summarize(SummaryContext context);

  List<MemoryCandidate> extractMemories(MemoryExtractionContext context);

  LlmResult chatWithToolLoop(ChatContext context, List<ToolSpec> tools, ToolExecutor executor, int maxRounds);

  LlmResult streamChat(ChatContext context, java.util.function.Consumer<String> onDelta, java.util.function.BooleanSupplier cancelled);

  LlmResult streamChat(ChatContext context, List<ToolSpec> tools, ToolExecutor executor, java.util.function.Consumer<String> onDelta, java.util.function.BooleanSupplier cancelled);

  static String stripEmoji(String s) {
    if (s == null || s.isEmpty()) {
      return s;
    }
    StringBuilder sb = new StringBuilder(s.length());
    int i = 0;
    while (i < s.length()) {
      int cp = s.codePointAt(i);
      int len = Character.charCount(cp);
      boolean emoji = (cp >= 0x1F000 && cp <= 0x1FAFF)
          || (cp >= 0x2600 && cp <= 0x27BF)
          || (cp >= 0x2300 && cp <= 0x23FF)
          || (cp >= 0x2190 && cp <= 0x21FF)
          || (cp >= 0x25A0 && cp <= 0x25FF)
          || (cp >= 0x2B00 && cp <= 0x2BFF)
          || (cp >= 0xFE00 && cp <= 0xFE0F)
          || cp == 0x200D || cp == 0x20E3;
      if (emoji) {
        i += len;
        while (i < s.length()) {
          int cp2 = s.codePointAt(i);
          if (cp2 == 0x200D || (cp2 >= 0xFE00 && cp2 <= 0xFE0F) || cp2 == 0x20E3) {
            i += Character.charCount(cp2);
          } else {
            break;
          }
        }
      } else {
        sb.appendCodePoint(cp);
        i += len;
      }
    }
    return sb.toString();
  }

  class ToolSpec {
    private String name;
    private String description;
    private Map<String, Object> parameters;

    public ToolSpec() {}

    public ToolSpec(String name, String description, Map<String, Object> parameters) {
      this.name = name;
      this.description = description;
      this.parameters = parameters;
    }

    public String getName() { return name; }
    public String getDescription() { return description; }
    public Map<String, Object> getParameters() { return parameters; }
    public void setName(String name) { this.name = name; }
    public void setDescription(String description) { this.description = description; }
    public void setParameters(Map<String, Object> parameters) { this.parameters = parameters; }
  }

  interface ToolExecutor {
    String execute(String name, String argumentsJson) throws Exception;
  }

 class ChatContext {
   private String userMessage;
   private String memorySummary;
   private String userMemoryProfile;
   private List<ConversationMessage> recentMessages;
   private String systemPrompt;
   private String intent;

   public ChatContext() {}

   public ChatContext(String userMessage, String memorySummary, List<ConversationMessage> recentMessages) {
     this.userMessage = userMessage;
     this.memorySummary = memorySummary;
     this.recentMessages = recentMessages;
   }

   public ChatContext(String userMessage, String memorySummary, String userMemoryProfile, List<ConversationMessage> recentMessages) {
     this.userMessage = userMessage;
     this.memorySummary = memorySummary;
     this.userMemoryProfile = userMemoryProfile;
     this.recentMessages = recentMessages;
   }

   public String getUserMessage() { return userMessage; }
   public String getMemorySummary() { return memorySummary; }
   public String getUserMemoryProfile() { return userMemoryProfile; }
   public List<ConversationMessage> getRecentMessages() { return recentMessages; }
   public void setUserMessage(String userMessage) { this.userMessage = userMessage; }
   public void setMemorySummary(String memorySummary) { this.memorySummary = memorySummary; }
   public void setUserMemoryProfile(String userMemoryProfile) { this.userMemoryProfile = userMemoryProfile; }
   public void setRecentMessages(List<ConversationMessage> recentMessages) { this.recentMessages = recentMessages; }
   public String getSystemPrompt() { return systemPrompt; }
   public void setSystemPrompt(String systemPrompt) { this.systemPrompt = systemPrompt; }
   public String getIntent() { return intent; }
   public void setIntent(String intent) { this.intent = intent; }
 }

  class MemoryExtractionContext {
    private List<ConversationMessage> messages;
    private List<MemoryCandidate> existingMemories;

    public MemoryExtractionContext() {}

    public MemoryExtractionContext(List<ConversationMessage> messages, List<MemoryCandidate> existingMemories) {
      this.messages = messages;
      this.existingMemories = existingMemories;
    }

    public List<ConversationMessage> getMessages() { return messages; }
    public List<MemoryCandidate> getExistingMemories() { return existingMemories; }
    public void setMessages(List<ConversationMessage> messages) { this.messages = messages; }
    public void setExistingMemories(List<MemoryCandidate> existingMemories) { this.existingMemories = existingMemories; }
  }

  class MemoryCandidate {
    private String memoryType;
    private String memoryKey;
    private String memoryValue;
    private Integer confidence;
    private String evidence;
    private Boolean shouldSave;

    public MemoryCandidate() {}

    public MemoryCandidate(String memoryType, String memoryKey, String memoryValue, Integer confidence, String evidence, Boolean shouldSave) {
      this.memoryType = memoryType;
      this.memoryKey = memoryKey;
      this.memoryValue = memoryValue;
      this.confidence = confidence;
      this.evidence = evidence;
      this.shouldSave = shouldSave;
    }

    public String getMemoryType() { return memoryType; }
    public String getMemoryKey() { return memoryKey; }
    public String getMemoryValue() { return memoryValue; }
    public Integer getConfidence() { return confidence; }
    public String getEvidence() { return evidence; }
    public Boolean getShouldSave() { return shouldSave; }
    public void setMemoryType(String memoryType) { this.memoryType = memoryType; }
    public void setMemoryKey(String memoryKey) { this.memoryKey = memoryKey; }
    public void setMemoryValue(String memoryValue) { this.memoryValue = memoryValue; }
    public void setConfidence(Integer confidence) { this.confidence = confidence; }
    public void setEvidence(String evidence) { this.evidence = evidence; }
    public void setShouldSave(Boolean shouldSave) { this.shouldSave = shouldSave; }
  }

  class SummaryContext {
    private String previousSummary;
    private List<ConversationMessage> messages;

    public SummaryContext() {}

    public SummaryContext(String previousSummary, List<ConversationMessage> messages) {
      this.previousSummary = previousSummary;
      this.messages = messages;
    }

    public String getPreviousSummary() { return previousSummary; }
    public List<ConversationMessage> getMessages() { return messages; }
    public void setPreviousSummary(String previousSummary) { this.previousSummary = previousSummary; }
    public void setMessages(List<ConversationMessage> messages) { this.messages = messages; }
  }

  class ConversationMessage {
    private String role;
    private String content;

    public ConversationMessage() {}

    public ConversationMessage(String role, String content) {
      this.role = role;
      this.content = content;
    }

    public String getRole() { return role; }
    public String getContent() { return content; }
    public void setRole(String role) { this.role = role; }
    public void setContent(String content) { this.content = content; }
  }

  class LlmResult {
    private String reply;
    private String avatarState;
    private List<String> emotionTags;
    private String suggestedAction;

    public LlmResult() {}

    public LlmResult(String reply, String avatarState, List<String> emotionTags, String suggestedAction) {
      this.reply = reply;
      this.avatarState = avatarState;
      this.emotionTags = emotionTags;
      this.suggestedAction = suggestedAction;
    }

    public String getReply() { return reply; }
    public String getAvatarState() { return avatarState; }
    public List<String> getEmotionTags() { return emotionTags == null ? Collections.<String>emptyList() : emotionTags; }
    public String getSuggestedAction() { return suggestedAction; }

    public void setReply(String reply) { this.reply = reply; }
    public void setAvatarState(String avatarState) { this.avatarState = avatarState; }
    public void setEmotionTags(List<String> emotionTags) { this.emotionTags = emotionTags; }
    public void setSuggestedAction(String suggestedAction) { this.suggestedAction = suggestedAction; }
  }
}
