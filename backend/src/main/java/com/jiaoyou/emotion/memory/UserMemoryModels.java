package com.jiaoyou.emotion.memory;

import java.time.Instant;
import java.util.List;

public class UserMemoryModels {
  public static class UserMemoryResponse {
    private Long id;
    private String memoryType;
    private String memoryKey;
    private String memoryValue;
    private Integer confidence;
    private Long sourceSessionId;
    private String sourceMessageIds;
    private Instant lastObservedAt;
    private Instant updatedAt;

    public UserMemoryResponse() {}

    public UserMemoryResponse(Long id, String memoryType, String memoryKey, String memoryValue, Integer confidence, Long sourceSessionId, String sourceMessageIds, Instant lastObservedAt, Instant updatedAt) {
      this.id = id;
      this.memoryType = memoryType;
      this.memoryKey = memoryKey;
      this.memoryValue = memoryValue;
      this.confidence = confidence;
      this.sourceSessionId = sourceSessionId;
      this.sourceMessageIds = sourceMessageIds;
      this.lastObservedAt = lastObservedAt;
      this.updatedAt = updatedAt;
    }

    public Long getId() { return id; }
    public String getMemoryType() { return memoryType; }
    public String getMemoryKey() { return memoryKey; }
    public String getMemoryValue() { return memoryValue; }
    public Integer getConfidence() { return confidence; }
    public Long getSourceSessionId() { return sourceSessionId; }
    public String getSourceMessageIds() { return sourceMessageIds; }
    public Instant getLastObservedAt() { return lastObservedAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setId(Long id) { this.id = id; }
    public void setMemoryType(String memoryType) { this.memoryType = memoryType; }
    public void setMemoryKey(String memoryKey) { this.memoryKey = memoryKey; }
    public void setMemoryValue(String memoryValue) { this.memoryValue = memoryValue; }
    public void setConfidence(Integer confidence) { this.confidence = confidence; }
    public void setSourceSessionId(Long sourceSessionId) { this.sourceSessionId = sourceSessionId; }
    public void setSourceMessageIds(String sourceMessageIds) { this.sourceMessageIds = sourceMessageIds; }
    public void setLastObservedAt(Instant lastObservedAt) { this.lastObservedAt = lastObservedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
  }

  public static class UserMemoryListResponse {
    private boolean memoryEnabled;
    private List<UserMemoryResponse> memories;

    public UserMemoryListResponse() {}

    public UserMemoryListResponse(boolean memoryEnabled, List<UserMemoryResponse> memories) {
      this.memoryEnabled = memoryEnabled;
      this.memories = memories;
    }

    public boolean isMemoryEnabled() { return memoryEnabled; }
    public List<UserMemoryResponse> getMemories() { return memories; }
    public void setMemoryEnabled(boolean memoryEnabled) { this.memoryEnabled = memoryEnabled; }
    public void setMemories(List<UserMemoryResponse> memories) { this.memories = memories; }
  }
}
