package com.jiaoyou.emotion.reminder;

import java.time.Instant;
import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.GeneratedValue;
import javax.persistence.GenerationType;
import javax.persistence.Id;
import javax.persistence.Table;

@Entity
@Table(name = "reminders")
public class ReminderEntity {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(name = "device_id", nullable = false, length = 128)
  private String deviceId;

  @Column(nullable = false, length = 500)
  private String content;

  @Column(name = "fire_at", nullable = false)
  private Instant fireAt;

  @Column(name = "repeat_rule", nullable = false, length = 16)
  private String repeatRule = "NONE";

  @Column(name = "repeat_until")
  private Instant repeatUntil;

  @Column(nullable = false, length = 16)
  private String status = "PENDING";

  @Column(nullable = false, length = 16)
  private String source = "DEVICE";

  @Column(name = "last_fired_at")
  private Instant lastFiredAt;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  public Long getId() { return id; }
  public Long getUserId() { return userId; }
  public String getDeviceId() { return deviceId; }
  public String getContent() { return content; }
  public Instant getFireAt() { return fireAt; }
  public String getRepeatRule() { return repeatRule; }
  public Instant getRepeatUntil() { return repeatUntil; }
  public String getStatus() { return status; }
  public String getSource() { return source; }
  public Instant getLastFiredAt() { return lastFiredAt; }
  public Instant getCreatedAt() { return createdAt; }
  public Instant getUpdatedAt() { return updatedAt; }

  public void setId(Long id) { this.id = id; }
  public void setUserId(Long userId) { this.userId = userId; }
  public void setDeviceId(String deviceId) { this.deviceId = deviceId; }
  public void setContent(String content) { this.content = content; }
  public void setFireAt(Instant fireAt) { this.fireAt = fireAt; }
  public void setRepeatRule(String repeatRule) { this.repeatRule = repeatRule; }
  public void setRepeatUntil(Instant repeatUntil) { this.repeatUntil = repeatUntil; }
  public void setStatus(String status) { this.status = status; }
  public void setSource(String source) { this.source = source; }
  public void setLastFiredAt(Instant lastFiredAt) { this.lastFiredAt = lastFiredAt; }
  public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
  public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
