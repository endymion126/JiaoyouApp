package com.jiaoyou.emotion.voicemsg;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface VoiceMessageRepository extends JpaRepository<VoiceMessageEntity, Long> {
  List<VoiceMessageEntity> findByUserIdOrderByCreatedAtDesc(Long userId);
  List<VoiceMessageEntity> findByUserIdAndDirectionOrderByCreatedAtDesc(Long userId, String direction);
  long countByUserIdAndDirectionAndStatus(Long userId, String direction, String status);
  Optional<VoiceMessageEntity> findByIdAndUserId(Long id, Long userId);
  List<VoiceMessageEntity> findByUserIdAndDirectionAndStatusOrderByCreatedAtAsc(Long userId, String direction, String status);
  List<VoiceMessageEntity> findByUserIdAndDirectionAndStatusInOrderByCreatedAtAsc(Long userId, String direction, List<String> statuses);
}
