package com.jiaoyou.emotion.chat;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ChatSessionRepository extends JpaRepository<ChatSessionEntity, Long> {
  List<ChatSessionEntity> findTop20ByUserIdAndSourceAndStatusOrderByUpdatedAtDesc(Long userId, String source, String status);

  ChatSessionEntity findFirstByUserIdAndSourceAndDeviceIdAndStatusOrderByIdDesc(Long userId, String source, String deviceId, String status);
  List<ChatSessionEntity> findByUserIdAndSourceAndDeviceIdOrderByCreatedAtAsc(Long userId, String source, String deviceId);
}