package com.jiaoyou.emotion.user;

import java.time.Instant;
import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.GeneratedValue;
import javax.persistence.GenerationType;
import javax.persistence.Id;
import javax.persistence.Table;

@Entity
@Table(name = "auth_identities")
public class AuthIdentityEntity {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(nullable = false, length = 32)
  private String provider;

  @Column(name = "provider_user_id", nullable = false, length = 128)
  private String providerUserId;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  public Long getId() { return id; }
  public Long getUserId() { return userId; }
  public String getProvider() { return provider; }
  public String getProviderUserId() { return providerUserId; }
  public Instant getCreatedAt() { return createdAt; }
  public void setId(Long id) { this.id = id; }
  public void setUserId(Long userId) { this.userId = userId; }
  public void setProvider(String provider) { this.provider = provider; }
  public void setProviderUserId(String providerUserId) { this.providerUserId = providerUserId; }
  public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
