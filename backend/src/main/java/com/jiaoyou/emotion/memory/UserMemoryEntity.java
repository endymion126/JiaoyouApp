package com.jiaoyou.emotion.memory;

import java.time.Instant;
import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.GeneratedValue;
import javax.persistence.GenerationType;
import javax.persistence.Id;
import javax.persistence.Lob;
import javax.persistence.Table;

@Entity
@Table(name = "user_memories")
public class UserMemoryEntity {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(name = "memory_type", nullable = false, length = 40)
  private String memoryType;

  @Column(name = "memory_key", nullable = false, length = 80)
  private String memoryKey;

  @Lob
  @Column(name = "memory_value", nullable = false)
  private String memoryValue;

  @Column(nullable = false)
  private Integer confidence;

  @Column(name = "source_session_id")
  private Long sourceSessionId;

  @Column(name = "source_message_ids", length = 500)
  private String sourceMessageIds;

  @Column(name = "last_observed_at")
  private Instant lastObservedAt;

  @Column(nullable = false, length = 32)
  private String status;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  public Long getId() { return id; }
  public Long getUserId() { return userId; }
  public String getMemoryType() { return memoryType; }
  public String getMemoryKey() { return memoryKey; }
  public String getMemoryValue() { return memoryValue; }
  public Integer getConfidence() { return confidence; }
  public Long getSourceSessionId() { return sourceSessionId; }
  public String getSourceMessageIds() { return sourceMessageIds; }
  public Instant getLastObservedAt() { return lastObservedAt; }
  public String getStatus() { return status; }
  public Instant getCreatedAt() { return createdAt; }
  public Instant getUpdatedAt() { return updatedAt; }

  public void setId(Long id) { this.id = id; }
  public void setUserId(Long userId) { this.userId = userId; }
  public void setMemoryType(String memoryType) { this.memoryType = memoryType; }
  public void setMemoryKey(String memoryKey) { this.memoryKey = memoryKey; }
  public void setMemoryValue(String memoryValue) { this.memoryValue = memoryValue; }
  public void setConfidence(Integer confidence) { this.confidence = confidence; }
  public void setSourceSessionId(Long sourceSessionId) { this.sourceSessionId = sourceSessionId; }
  public void setSourceMessageIds(String sourceMessageIds) { this.sourceMessageIds = sourceMessageIds; }
  public void setLastObservedAt(Instant lastObservedAt) { this.lastObservedAt = lastObservedAt; }
  public void setStatus(String status) { this.status = status; }
  public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
  public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
