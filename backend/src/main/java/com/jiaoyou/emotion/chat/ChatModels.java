package com.jiaoyou.emotion.chat;

import java.time.Instant;
import java.util.List;
import javax.validation.constraints.NotBlank;

public final class ChatModels {
  private ChatModels() {}

  public static class CreateSessionRequest {
    private String title;
    private String source;
    private String deviceId;
    public CreateSessionRequest() {}
    public CreateSessionRequest(String title, String source) { this.title = title; this.source = source; }
    public String getTitle() { return title; }
    public String getSource() { return source; }
    public String getDeviceId() { return deviceId; }
    public void setTitle(String title) { this.title = title; }
    public void setSource(String source) { this.source = source; }
    public void setDeviceId(String deviceId) { this.deviceId = deviceId; }
  }

  public static class ChatSessionResponse {
    private Long id;
    private String title;
    private String source;
    private String deviceId;
    private Instant createdAt;
    public ChatSessionResponse() {}
    public ChatSessionResponse(Long id, String title, String source, Instant createdAt) { this.id = id; this.title = title; this.source = source; this.createdAt = createdAt; }
    public Long getId() { return id; }
    public String getTitle() { return title; }
    public String getSource() { return source; }
    public String getDeviceId() { return deviceId; }
    public Instant getCreatedAt() { return createdAt; }
    public void setId(Long id) { this.id = id; }
    public void setTitle(String title) { this.title = title; }
    public void setSource(String source) { this.source = source; }
    public void setDeviceId(String deviceId) { this.deviceId = deviceId; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
  }

  public static class SendMessageRequest {
    @NotBlank
    private String content;
    private String source;
    public SendMessageRequest() {}
    public SendMessageRequest(String content, String source) { this.content = content; this.source = source; }
    public String getContent() { return content; }
    public String getSource() { return source; }
    public void setContent(String content) { this.content = content; }
    public void setSource(String source) { this.source = source; }
  }

  public static class ChatMessageResponse {
    private Long messageId;
    private Long userMessageId;
    private Long sessionId;
    private String content;
    private String avatarState;
    private List<String> emotionTags;
    private String suggestedAction;
    private String riskLevel;
    public ChatMessageResponse() {}
    public ChatMessageResponse(Long messageId, String content, String avatarState, List<String> emotionTags, String suggestedAction, String riskLevel) {
      this(messageId, null, null, content, avatarState, emotionTags, suggestedAction, riskLevel);
    }
    public ChatMessageResponse(Long messageId, Long userMessageId, Long sessionId, String content, String avatarState, List<String> emotionTags, String suggestedAction, String riskLevel) {
      this.messageId = messageId;
      this.userMessageId = userMessageId;
      this.sessionId = sessionId;
      this.content = content;
      this.avatarState = avatarState;
      this.emotionTags = emotionTags;
      this.suggestedAction = suggestedAction;
      this.riskLevel = riskLevel;
    }
    public Long getMessageId() { return messageId; }
    public Long getUserMessageId() { return userMessageId; }
    public Long getSessionId() { return sessionId; }
    public String getContent() { return content; }
    public String getAvatarState() { return avatarState; }
    public List<String> getEmotionTags() { return emotionTags; }
    public String getSuggestedAction() { return suggestedAction; }
    public String getRiskLevel() { return riskLevel; }
    public void setMessageId(Long messageId) { this.messageId = messageId; }
    public void setUserMessageId(Long userMessageId) { this.userMessageId = userMessageId; }
    public void setSessionId(Long sessionId) { this.sessionId = sessionId; }
    public void setContent(String content) { this.content = content; }
    public void setAvatarState(String avatarState) { this.avatarState = avatarState; }
    public void setEmotionTags(List<String> emotionTags) { this.emotionTags = emotionTags; }
    public void setSuggestedAction(String suggestedAction) { this.suggestedAction = suggestedAction; }
    public void setRiskLevel(String riskLevel) { this.riskLevel = riskLevel; }
  }

  public static class ChatMessageItemResponse {
    private Long id;
    private Long sessionId;
    private String role;
    private String content;
    private String avatarState;
    private String emotionTags;
    private Instant createdAt;

    public ChatMessageItemResponse() {}

    public ChatMessageItemResponse(Long id, Long sessionId, String role, String content, String avatarState, String emotionTags, Instant createdAt) {
      this.id = id;
      this.sessionId = sessionId;
      this.role = role;
      this.content = content;
      this.avatarState = avatarState;
      this.emotionTags = emotionTags;
      this.createdAt = createdAt;
    }

    public Long getId() { return id; }
    public Long getSessionId() { return sessionId; }
    public String getRole() { return role; }
    public String getContent() { return content; }
    public String getAvatarState() { return avatarState; }
    public String getEmotionTags() { return emotionTags; }
    public Instant getCreatedAt() { return createdAt; }
    public void setId(Long id) { this.id = id; }
    public void setSessionId(Long sessionId) { this.sessionId = sessionId; }
    public void setRole(String role) { this.role = role; }
    public void setContent(String content) { this.content = content; }
    public void setAvatarState(String avatarState) { this.avatarState = avatarState; }
    public void setEmotionTags(String emotionTags) { this.emotionTags = emotionTags; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
  }

  public static class ChatDailyHistoryResponse {
    private String date;
    private int messageCount;
    private List<ChatMessageItemResponse> messages;

    public ChatDailyHistoryResponse() {}

    public ChatDailyHistoryResponse(String date, int messageCount, List<ChatMessageItemResponse> messages) {
      this.date = date;
      this.messageCount = messageCount;
      this.messages = messages;
    }

    public String getDate() { return date; }
    public int getMessageCount() { return messageCount; }
    public List<ChatMessageItemResponse> getMessages() { return messages; }
    public void setDate(String date) { this.date = date; }
    public void setMessageCount(int messageCount) { this.messageCount = messageCount; }
    public void setMessages(List<ChatMessageItemResponse> messages) { this.messages = messages; }
  }

  public static class DeleteDailyHistoryResponse {
    private String date;
    private long deletedCount;

    public DeleteDailyHistoryResponse() {}

    public DeleteDailyHistoryResponse(String date, long deletedCount) {
      this.date = date;
      this.deletedCount = deletedCount;
    }

    public String getDate() { return date; }
    public long getDeletedCount() { return deletedCount; }
    public void setDate(String date) { this.date = date; }
    public void setDeletedCount(long deletedCount) { this.deletedCount = deletedCount; }
  }
}
