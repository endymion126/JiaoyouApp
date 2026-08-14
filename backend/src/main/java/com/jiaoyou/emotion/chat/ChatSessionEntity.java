package com.jiaoyou.emotion.chat;

import java.time.Instant;
import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.GeneratedValue;
import javax.persistence.GenerationType;
import javax.persistence.Id;
import javax.persistence.Table;

@Entity
@Table(name = "chat_sessions")
public class ChatSessionEntity {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(nullable = false, length = 160)
  private String title;

  @Column(nullable = false, length = 32)
  private String source;

  @Column(name = "device_id", length = 100)
  private String deviceId;

  @Column(nullable = false, length = 32)
  private String status;

  @Column(name = "memory_summary")
  private String memorySummary;

  @Column(name = "summarized_message_count", nullable = false)
  private Integer summarizedMessageCount;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  public Long getId() { return id; }
  public Long getUserId() { return userId; }
  public String getTitle() { return title; }
  public String getSource() { return source; }
  public String getDeviceId() { return deviceId; }
  public String getStatus() { return status; }
  public String getMemorySummary() { return memorySummary; }
  public Integer getSummarizedMessageCount() { return summarizedMessageCount; }
  public Instant getCreatedAt() { return createdAt; }
  public Instant getUpdatedAt() { return updatedAt; }

  public void setId(Long id) { this.id = id; }
  public void setUserId(Long userId) { this.userId = userId; }
  public void setTitle(String title) { this.title = title; }
  public void setSource(String source) { this.source = source; }
  public void setDeviceId(String deviceId) { this.deviceId = deviceId; }
  public void setStatus(String status) { this.status = status; }
  public void setMemorySummary(String memorySummary) { this.memorySummary = memorySummary; }
  public void setSummarizedMessageCount(Integer summarizedMessageCount) { this.summarizedMessageCount = summarizedMessageCount; }
  public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
  public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
