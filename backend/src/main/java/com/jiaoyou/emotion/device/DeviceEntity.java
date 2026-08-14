package com.jiaoyou.emotion.device;

import java.time.Instant;
import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.GeneratedValue;
import javax.persistence.GenerationType;
import javax.persistence.Id;
import javax.persistence.Table;

@Entity
@Table(name = "devices")
public class DeviceEntity {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "device_id", nullable = false, unique = true, length = 100)
  private String deviceId;

  @Column(nullable = false, length = 120)
  private String name;

  @Column(name = "device_type", nullable = false, length = 60)
  private String deviceType;

  @Column(name = "device_token_hash", nullable = false, length = 255)
  private String deviceTokenHash;

  @Column(nullable = false, length = 32)
  private String status;

  @Column(name = "firmware_version", length = 60)
  private String firmwareVersion;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  public Long getId() { return id; }
  public String getDeviceId() { return deviceId; }
  public String getName() { return name; }
  public String getDeviceType() { return deviceType; }
  public String getDeviceTokenHash() { return deviceTokenHash; }
  public String getStatus() { return status; }
  public String getFirmwareVersion() { return firmwareVersion; }
  public Instant getCreatedAt() { return createdAt; }
  public Instant getUpdatedAt() { return updatedAt; }
  public void setId(Long id) { this.id = id; }
  public void setDeviceId(String deviceId) { this.deviceId = deviceId; }
  public void setName(String name) { this.name = name; }
  public void setDeviceType(String deviceType) { this.deviceType = deviceType; }
  public void setDeviceTokenHash(String deviceTokenHash) { this.deviceTokenHash = deviceTokenHash; }
  public void setStatus(String status) { this.status = status; }
  public void setFirmwareVersion(String firmwareVersion) { this.firmwareVersion = firmwareVersion; }
  public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
  public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
