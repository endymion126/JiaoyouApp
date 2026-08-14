package com.jiaoyou.emotion.reminder;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jiaoyou.emotion.llm.LlmGateway;
import com.jiaoyou.emotion.llm.LlmGateway.ChatContext;
import com.jiaoyou.emotion.llm.LlmGateway.LlmResult;
import com.jiaoyou.emotion.llm.LlmGateway.ToolExecutor;
import com.jiaoyou.emotion.llm.LlmGateway.ToolSpec;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class ReminderService {
  private static final Logger log = LoggerFactory.getLogger(ReminderService.class);
  private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
  private static final String PENDING = "PENDING";
  private static final String DONE = "DONE";
  private static final String CANCELLED = "CANCELLED";
  private static final String NOTIFIED = "NOTIFIED";
  private static final String PLAYED = "PLAYED";

  private final ReminderRepository repository;
  private final LlmGateway llmGateway;
  private final ObjectMapper objectMapper;

  public ReminderService(ReminderRepository repository, LlmGateway llmGateway, ObjectMapper objectMapper) {
    this.repository = repository;
    this.llmGateway = llmGateway;
    this.objectMapper = objectMapper;
  }

  @Transactional
  public ReminderEntity create(Long userId, String deviceId, String content, Instant fireAt, String repeat, String source) {
    Instant now = Instant.now();
    ReminderEntity r = new ReminderEntity();
    r.setUserId(userId);
    r.setDeviceId(deviceId);
    r.setContent(content);
    r.setFireAt(fireAt);
    r.setRepeatRule(repeat == null ? "NONE" : repeat.toUpperCase());
    r.setStatus(PENDING);
    r.setSource(source == null ? "DEVICE" : source.toUpperCase());
    r.setCreatedAt(now);
    r.setUpdatedAt(now);
    return repository.save(r);
  }

  public String createFromTool(Long userId, String deviceId, String argumentsJson) {
    Map<String, Object> args = parseArgs(argumentsJson);
    String content = str(args.get("content"));
    String fireAtRaw = str(args.get("fire_at"));
    String repeat = str(args.get("repeat"));
    if (!StringUtils.hasText(content)) {
      return "提醒内容为空，未创建。";
    }
    if (!StringUtils.hasText(fireAtRaw)) {
      return "提醒时间不明确，请说明具体时间，例如明天上午8点。";
    }
    Instant fireAt;
    try {
      fireAt = parseFireAt(fireAtRaw);
    } catch (Exception ex) {
      return "无法识别时间" + fireAtRaw + "，请换种说法，例如明天上午8点。";
    }
    if (fireAt.isBefore(Instant.now().minusSeconds(60))) {
      return "时间已过期，请设置一个未来的时间。";
    }
    ReminderEntity r = create(userId, deviceId, content, fireAt, repeat, "DEVICE");
    log.info("reminder_created id={} userId={} deviceId={} fireAt={} content={}", r.getId(), userId, deviceId, r.getFireAt(), content);
    String msg = "已设置提醒：" + content + "，时间：" + formatTime(r.getFireAt());
    if (isRepeating(r)) {
      msg += "（重复：" + r.getRepeatRule() + "）";
    }
    msg += "。到点会在设备上播报。";
    return msg;
  }

  public String extractAndCreate(Long userId, String deviceId, String text) {
    String now = ZonedDateTime.now(ZONE).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
    ToolSpec createTool = new ToolSpec("create_reminder",
        "为用户创建定时提醒，到点在其ESP32设备上语音播报。当前时间(Asia/Shanghai): " + now + "。fire_at请输出ISO8601带+08:00。",
        createReminderSchema());
    List<ToolSpec> tools = new ArrayList<ToolSpec>();
    tools.add(createTool);
    final Long uid = userId;
    final String did = deviceId;
    ToolExecutor executor = (name, args) -> {
      if ("create_reminder".equals(name)) {
        return createFromTool(uid, did, args);
      }
      return "未知工具: " + name;
    };
    ChatContext ctx = new ChatContext(text, null, Collections.<com.jiaoyou.emotion.llm.LlmGateway.ConversationMessage>emptyList());
    LlmResult result = llmGateway.chatWithToolLoop(ctx, tools, executor, 3);
    return result.getReply();
  }

  public String listAsTool(Long userId) {
    List<ReminderEntity> list = upcoming(userId);
    if (list.isEmpty()) {
      return "当前没有未播报的提醒。";
    }
    StringBuilder sb = new StringBuilder("你有以下提醒：");
    for (ReminderEntity r : list) {
      sb.append(formatTime(r.getFireAt())).append("，").append(r.getContent()).append("；");
    }
    return sb.toString();
  }

  public String cancelAsTool(Long userId, String argumentsJson) {
    Map<String, Object> args = parseArgs(argumentsJson);
    String keyword = str(args.get("content"));
    List<ReminderEntity> list = upcoming(userId);
    if (list.isEmpty()) {
      return "当前没有可取消的提醒。";
    }
    ReminderEntity target = null;
    if (StringUtils.hasText(keyword)) {
      for (ReminderEntity r : list) {
        if (r.getContent() != null && r.getContent().contains(keyword)) {
          target = r;
          break;
        }
      }
    }
    if (target == null) {
      target = list.get(0);
    }
    cancel(target.getId(), userId);
    return "已取消提醒：" + target.getContent() + "。";
  }

  public List<ReminderEntity> upcoming(Long userId) {
    List<ReminderEntity> all = repository.findByUserIdOrderByFireAtAsc(userId);
    List<ReminderEntity> out = new ArrayList<ReminderEntity>();
    for (ReminderEntity r : all) {
      if (PENDING.equals(r.getStatus()) || NOTIFIED.equals(r.getStatus())) {
        out.add(r);
      }
    }
    return out;
  }

  @Transactional
  public void cancel(Long id, Long userId) {
    repository.findById(id).ifPresent(r -> {
      if (r.getUserId().equals(userId)) {
        r.setStatus(CANCELLED);
        r.setUpdatedAt(Instant.now());
        repository.save(r);
      }
    });
  }

  @Transactional
  public void done(Long id, Long userId) {
    repository.findById(id).ifPresent(r -> {
      if (r.getUserId().equals(userId)) {
        r.setStatus(DONE);
        r.setUpdatedAt(Instant.now());
        repository.save(r);
      }
    });
  }

  @Transactional
  public void delete(Long id, Long userId) {
    repository.findById(id).ifPresent(r -> {
      if (r.getUserId().equals(userId)) {
        repository.deleteById(id);
      }
    });
  }

  public List<ReminderEntity> findDue(Instant now) {
    return repository.findByStatusAndFireAtBefore(PENDING, now);
  }

  @Transactional
  public void markFiredOrScheduleNext(ReminderEntity r) {
    if (isRepeating(r)) {
      Instant next = computeNextFire(r);
      if (r.getRepeatUntil() != null && next.isAfter(r.getRepeatUntil())) {
        r.setStatus(PLAYED);
      } else {
        r.setFireAt(next);
        r.setStatus(PENDING);
      }
    } else {
      r.setStatus(PLAYED);
    }
    r.setLastFiredAt(Instant.now());
    r.setUpdatedAt(Instant.now());
    repository.save(r);
  }

  @Transactional
  public List<ReminderEntity> findNewlyDueAndNotify(Long userId) {
    Instant now = Instant.now();
    List<ReminderEntity> newly = new ArrayList<ReminderEntity>();
    for (ReminderEntity r : repository.findByUserIdOrderByFireAtAsc(userId)) {
      if (PENDING.equals(r.getStatus()) && r.getFireAt() != null && !r.getFireAt().isAfter(now)) {
        r.setStatus(NOTIFIED);
        r.setUpdatedAt(now);
        repository.save(r);
        newly.add(r);
      }
    }
    if (!newly.isEmpty()) {
      log.info("reminder_newly_due_notified userId={} count={}", userId, newly.size());
    }
    return newly;
  }

  public List<ReminderEntity> findUnplayed(Long userId) {
    Instant now = Instant.now();
    List<ReminderEntity> out = new ArrayList<ReminderEntity>();
    for (ReminderEntity r : repository.findByUserIdOrderByFireAtAsc(userId)) {
      if (r.getFireAt() == null || r.getFireAt().isAfter(now)) {
        continue;
      }
      if (PENDING.equals(r.getStatus()) || NOTIFIED.equals(r.getStatus())) {
        out.add(r);
      }
    }
    return out;
  }

  public String formatRemindersForPlayback(List<ReminderEntity> list) {
    if (list == null || list.isEmpty()) {
      return "";
    }
    StringBuilder sb = new StringBuilder();
    for (ReminderEntity r : list) {
      sb.append("提醒，").append(formatTime(r.getFireAt())).append("，").append(r.getContent()).append("。");
    }
    return sb.toString();
  }

  @Transactional
  public void markPlayed(List<ReminderEntity> list) {
    if (list == null || list.isEmpty()) {
      return;
    }
    for (ReminderEntity r : list) {
      markFiredOrScheduleNext(r);
    }
    log.info("reminder_marked_played count={}", list.size());
  }

  @Transactional
  public String playDueRemindersAsTool(Long userId) {
    List<ReminderEntity> unplayed = findUnplayed(userId);
    if (unplayed.isEmpty()) {
      return "当前没有需要播报的提醒。";
    }
    String text = "为你播报提醒。" + formatRemindersForPlayback(unplayed);
    markPlayed(unplayed);
    return text;
  }

  private boolean isRepeating(ReminderEntity r) {
    return r.getRepeatRule() != null && !"NONE".equalsIgnoreCase(r.getRepeatRule());
  }

  private Instant computeNextFire(ReminderEntity r) {
    ZonedDateTime base = r.getFireAt().atZone(ZONE);
    String rule = r.getRepeatRule().toUpperCase();
    ZonedDateTime next = base;
    if ("WEEKLY".equals(rule)) {
      next = base.plusWeeks(1);
    } else if ("WEEKDAYS".equals(rule)) {
      next = base.plusDays(1);
      while (next.getDayOfWeek().getValue() >= 6) {
        next = next.plusDays(1);
      }
    } else {
      next = base.plusDays(1);
    }
    return next.toInstant();
  }

  private Instant parseFireAt(String raw) {
    String s = raw.trim();
    try { return OffsetDateTime.parse(s).toInstant(); } catch (Exception ignore) {}
    try { return Instant.parse(s); } catch (Exception ignore) {}
    try {
      LocalDateTime ldt = LocalDateTime.parse(s.replace(' ', 'T'));
      return ldt.atZone(ZONE).toInstant();
    } catch (Exception ignore) {}
    try {
      LocalDate d = LocalDate.parse(s);
      return d.atTime(9, 0).atZone(ZONE).toInstant();
    } catch (Exception ignore) {}
    Matcher m = Pattern.compile("(\\d+)\\s*(分钟|分|min)后?").matcher(s);
    if (m.find()) { return Instant.now().plusSeconds(Long.parseLong(m.group(1)) * 60); }
    m = Pattern.compile("(\\d+)\\s*(小时|时|h)后?").matcher(s);
    if (m.find()) { return Instant.now().plusSeconds(Long.parseLong(m.group(1)) * 3600); }
    m = Pattern.compile("(\\d+)\\s*(天|d)后?").matcher(s);
    if (m.find()) { return Instant.now().plusSeconds(Long.parseLong(m.group(1)) * 86400); }
    ZonedDateTime znow = ZonedDateTime.now(ZONE);
    ZonedDateTime target = null;
    if (s.contains("明天")) { target = znow.plusDays(1); }
    else if (s.contains("后天")) { target = znow.plusDays(2); }
    else if (s.contains("今天")) { target = znow; }
    if (target != null) {
      Matcher tm = Pattern.compile("(\\d{1,2})[点时:](\\d{0,2})").matcher(s);
      if (tm.find()) {
        int hh = Integer.parseInt(tm.group(1));
        int mm = (tm.group(2) == null || tm.group(2).isEmpty()) ? 0 : Integer.parseInt(tm.group(2));
        return target.withHour(hh).withMinute(mm).withSecond(0).withNano(0).toInstant();
      }
      Matcher ampm = Pattern.compile("(上午|下午|早上|晚上)(\\d{1,2})[点时]").matcher(s);
      if (ampm.find()) {
        int hh = Integer.parseInt(ampm.group(2));
        if (("下午".equals(ampm.group(1)) || "晚上".equals(ampm.group(1))) && hh < 12) { hh += 12; }
        return target.withHour(hh).withMinute(0).withSecond(0).withNano(0).toInstant();
      }
      return target.withHour(9).withMinute(0).withSecond(0).withNano(0).toInstant();
    }
    throw new IllegalArgumentException("无法解析时间: " + raw);
  }

  private String formatTime(Instant instant) {
    return instant.atZone(ZONE).format(DateTimeFormatter.ofPattern("MM月dd日 HH:mm"));
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> parseArgs(String json) {
    if (!StringUtils.hasText(json)) { return new LinkedHashMap<String, Object>(); }
    try {
      return objectMapper.readValue(json, Map.class);
    } catch (Exception ex) {
      return new LinkedHashMap<String, Object>();
    }
  }

  private String str(Object o) { return o == null ? null : String.valueOf(o); }

  public static Map<String, Object> createReminderSchema() {
    Map<String, Object> props = new LinkedHashMap<String, Object>();
    Map<String, Object> fireAt = new LinkedHashMap<String, Object>();
    fireAt.put("type", "string");
    fireAt.put("description", "触发时间，ISO8601带+08:00，例如 2026-07-06T08:00:00+08:00");
    Map<String, Object> content = new LinkedHashMap<String, Object>();
    content.put("type", "string");
    content.put("description", "提醒内容");
    Map<String, Object> repeat = new LinkedHashMap<String, Object>();
    repeat.put("type", "string");
    repeat.put("enum", Arrays.asList("NONE", "DAILY", "WEEKLY", "WEEKDAYS"));
    props.put("fire_at", fireAt);
    props.put("content", content);
    props.put("repeat", repeat);
    Map<String, Object> schema = new LinkedHashMap<String, Object>();
    schema.put("type", "object");
    schema.put("properties", props);
    schema.put("required", Arrays.asList("fire_at", "content"));
    return schema;
  }

  public static Map<String, Object> cancelReminderSchema() {
    Map<String, Object> props = new LinkedHashMap<String, Object>();
    Map<String, Object> content = new LinkedHashMap<String, Object>();
    content.put("type", "string");
    content.put("description", "要取消的提醒内容关键词，可留空表示取消最近一条");
    props.put("content", content);
    Map<String, Object> schema = new LinkedHashMap<String, Object>();
    schema.put("type", "object");
    schema.put("properties", props);
    return schema;
  }
}
