package com.jiaoyou.emotion.memory;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserMemoryRepository extends JpaRepository<UserMemoryEntity, Long> {
  List<UserMemoryEntity> findByUserIdAndStatusOrderByUpdatedAtDesc(Long userId, String status);

  Optional<UserMemoryEntity> findByUserIdAndMemoryTypeAndMemoryKeyAndStatus(Long userId, String memoryType, String memoryKey, String status);

  Optional<UserMemoryEntity> findByIdAndUserIdAndStatus(Long id, Long userId, String status);
}
