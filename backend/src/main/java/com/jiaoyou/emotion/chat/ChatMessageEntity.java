package com.jiaoyou.emotion.chat;

import java.time.Instant;
import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.GeneratedValue;
import javax.persistence.GenerationType;
import javax.persistence.Id;
import javax.persistence.Lob;
import javax.persistence.Table;

@Entity
@Table(name = "chat_messages")
public class ChatMessageEntity {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "session_id", nullable = false)
  private Long sessionId;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(nullable = false, length = 32)
  private String role;

  @Lob
  @Column(nullable = false)
  private String content;

  @Column(name = "avatar_state", length = 32)
  private String avatarState;

  @Column(name = "emotion_tags", length = 500)
  private String emotionTags;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  public Long getId() { return id; }
  public Long getSessionId() { return sessionId; }
  public Long getUserId() { return userId; }
  public String getRole() { return role; }
  public String getContent() { return content; }
  public String getAvatarState() { return avatarState; }
  public String getEmotionTags() { return emotionTags; }
  public Instant getCreatedAt() { return createdAt; }

  public void setId(Long id) { this.id = id; }
  public void setSessionId(Long sessionId) { this.sessionId = sessionId; }
  public void setUserId(Long userId) { this.userId = userId; }
  public void setRole(String role) { this.role = role; }
  public void setContent(String content) { this.content = content; }
  public void setAvatarState(String avatarState) { this.avatarState = avatarState; }
  public void setEmotionTags(String emotionTags) { this.emotionTags = emotionTags; }
  public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
