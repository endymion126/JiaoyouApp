package com.jiaoyou.emotion.reminder;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReminderRepository extends JpaRepository<ReminderEntity, Long> {
  List<ReminderEntity> findByUserIdOrderByFireAtAsc(Long userId);
  List<ReminderEntity> findByStatusAndFireAtBefore(String status, Instant fireAt);
}
