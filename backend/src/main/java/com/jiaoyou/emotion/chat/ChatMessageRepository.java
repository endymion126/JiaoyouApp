package com.jiaoyou.emotion.chat;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ChatMessageRepository extends JpaRepository<ChatMessageEntity, Long> {
  List<ChatMessageEntity> findBySessionIdOrderByCreatedAtAsc(Long sessionId);

  List<ChatMessageEntity> findBySessionIdInOrderByCreatedAtAsc(List<Long> sessionIds);

  List<ChatMessageEntity> findBySessionIdInAndCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtAsc(List<Long> sessionIds, Instant startAt, Instant endAt);

  List<ChatMessageEntity> findTop10BySessionIdOrderByCreatedAtDesc(Long sessionId);

  List<ChatMessageEntity> findByUserIdAndCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtAsc(Long userId, Instant startAt, Instant endAt);

  long deleteByUserIdAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(Long userId, Instant startAt, Instant endAt);

  @Query("SELECT m FROM ChatMessageEntity m WHERE m.userId = :userId AND m.createdAt >= :startAt "
      + "AND m.createdAt < :endAt AND m.sessionId IN "
      + "(SELECT s.id FROM ChatSessionEntity s WHERE s.source = :source) ORDER BY m.createdAt ASC")
  List<ChatMessageEntity> findByUserIdAndCreatedAtBetweenAndSessionSource(
      @Param("userId") Long userId, @Param("startAt") Instant startAt,
      @Param("endAt") Instant endAt, @Param("source") String source);

  @Modifying
  @Query("DELETE FROM ChatMessageEntity m WHERE m.userId = :userId AND m.createdAt >= :startAt "
      + "AND m.createdAt < :endAt AND m.sessionId IN "
      + "(SELECT s.id FROM ChatSessionEntity s WHERE s.source = :source)")
  int deleteByUserIdAndCreatedAtBetweenAndSessionSource(
      @Param("userId") Long userId, @Param("startAt") Instant startAt,
      @Param("endAt") Instant endAt, @Param("source") String source);
}