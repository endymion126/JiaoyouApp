package com.jiaoyou.emotion.device;

import java.time.Instant;
import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.GeneratedValue;
import javax.persistence.GenerationType;
import javax.persistence.Id;
import javax.persistence.Table;

@Entity
@Table(name = "device_bindings")
public class DeviceBindingEntity {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(name = "device_pk", nullable = false)
  private Long devicePk;

  @Column(nullable = false, length = 32)
  private String status;

  @Column(name = "bound_at", nullable = false)
  private Instant boundAt;

  public Long getId() { return id; }
  public Long getUserId() { return userId; }
  public Long getDevicePk() { return devicePk; }
  public String getStatus() { return status; }
  public Instant getBoundAt() { return boundAt; }
  public void setId(Long id) { this.id = id; }
  public void setUserId(Long userId) { this.userId = userId; }
  public void setDevicePk(Long devicePk) { this.devicePk = devicePk; }
  public void setStatus(String status) { this.status = status; }
  public void setBoundAt(Instant boundAt) { this.boundAt = boundAt; }
}
