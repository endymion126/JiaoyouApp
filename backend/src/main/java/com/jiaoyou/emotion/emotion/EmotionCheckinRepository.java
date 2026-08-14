package com.jiaoyou.emotion.emotion;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface EmotionCheckinRepository extends JpaRepository<EmotionCheckinEntity, Long> {
  List<EmotionCheckinEntity> findTop20ByUserIdOrderByCreatedAtDesc(Long userId);

  List<EmotionCheckinEntity> findByUserIdAndCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtAsc(Long userId, Instant startAt, Instant endAt);
}
