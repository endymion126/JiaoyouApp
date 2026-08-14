package com.jiaoyou.emotion.voicemsg;

import java.time.Instant;
import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.GeneratedValue;
import javax.persistence.GenerationType;
import javax.persistence.Id;
import javax.persistence.Table;

@Entity
@Table(name = "voice_messages")
public class VoiceMessageEntity {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(name = "device_id", nullable = false, length = 128)
  private String deviceId;

  @Column(nullable = false, length = 16)
  private String direction;

  @Column(name = "audio_file", nullable = false, length = 128)
  private String audioFile;

  @Column(name = "audio_format", nullable = false, length = 16)
  private String audioFormat = "wav";

  @Column(name = "asr_text", length = 1000)
  private String asrText;

  @Column(name = "duration_ms")
  private int durationMs;

  @Column(nullable = false, length = 16)
  private String status = "UNREAD";

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "read_at")
  private Instant readAt;

  public Long getId() { return id; }
  public Long getUserId() { return userId; }
  public String getDeviceId() { return deviceId; }
  public String getDirection() { return direction; }
  public String getAudioFile() { return audioFile; }
  public String getAudioFormat() { return audioFormat; }
  public String getAsrText() { return asrText; }
  public int getDurationMs() { return durationMs; }
  public String getStatus() { return status; }
  public Instant getCreatedAt() { return createdAt; }
  public Instant getReadAt() { return readAt; }

  public void setId(Long id) { this.id = id; }
  public void setUserId(Long userId) { this.userId = userId; }
  public void setDeviceId(String deviceId) { this.deviceId = deviceId; }
  public void setDirection(String direction) { this.direction = direction; }
  public void setAudioFile(String audioFile) { this.audioFile = audioFile; }
  public void setAudioFormat(String audioFormat) { this.audioFormat = audioFormat; }
  public void setAsrText(String asrText) { this.asrText = asrText; }
  public void setDurationMs(int durationMs) { this.durationMs = durationMs; }
  public void setStatus(String status) { this.status = status; }
  public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
  public void setReadAt(Instant readAt) { this.readAt = readAt; }
}
