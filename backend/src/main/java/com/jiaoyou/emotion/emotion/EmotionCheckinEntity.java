package com.jiaoyou.emotion.emotion;

import java.time.Instant;
import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.GeneratedValue;
import javax.persistence.GenerationType;
import javax.persistence.Id;
import javax.persistence.Table;

@Entity
@Table(name = "emotion_checkins")
public class EmotionCheckinEntity {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(name = "session_id")
  private Long sessionId;

  @Column(nullable = false, length = 32)
  private String emotion;

  @Column(nullable = false)
  private Integer intensity;

  @Column(length = 32)
  private String scene;

  @Column(length = 1000)
  private String note;

  @Column(nullable = false, length = 32)
  private String source;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  public Long getId() { return id; }
  public Long getUserId() { return userId; }
  public Long getSessionId() { return sessionId; }
  public String getEmotion() { return emotion; }
  public Integer getIntensity() { return intensity; }
  public String getScene() { return scene; }
  public String getNote() { return note; }
  public String getSource() { return source; }
  public Instant getCreatedAt() { return createdAt; }

  public void setId(Long id) { this.id = id; }
  public void setUserId(Long userId) { this.userId = userId; }
  public void setSessionId(Long sessionId) { this.sessionId = sessionId; }
  public void setEmotion(String emotion) { this.emotion = emotion; }
  public void setIntensity(Integer intensity) { this.intensity = intensity; }
  public void setScene(String scene) { this.scene = scene; }
  public void setNote(String note) { this.note = note; }
  public void setSource(String source) { this.source = source; }
  public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
