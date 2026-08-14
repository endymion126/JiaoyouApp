package com.jiaoyou.emotion.user;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AuthIdentityRepository extends JpaRepository<AuthIdentityEntity, Long> {
  Optional<AuthIdentityEntity> findByProviderAndProviderUserId(String provider, String providerUserId);
}
