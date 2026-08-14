package com.jiaoyou.emotion.emotion;

import com.jiaoyou.emotion.common.ApiResponse;
import com.jiaoyou.emotion.user.CurrentUserService;
import com.jiaoyou.emotion.user.UserEntity;
import java.time.Instant;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.validation.Valid;
import javax.validation.constraints.Max;
import javax.validation.constraints.Min;
import javax.validation.constraints.NotBlank;
import javax.validation.constraints.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/emotions")
public class EmotionController {
  private static final Logger log = LoggerFactory.getLogger(EmotionController.class);
  private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Shanghai");
  private static final List<String> WEEK_DAYS = Arrays.asList("一", "二", "三", "四", "五", "六", "日");

  private final EmotionCheckinRepository checkinRepository;
  private final CurrentUserService currentUserService;

  public EmotionController(EmotionCheckinRepository checkinRepository, CurrentUserService currentUserService) {
    this.checkinRepository = checkinRepository;
    this.currentUserService = currentUserService;
  }

  @PostMapping("/checkins")
  public ApiResponse<Map<String, Object>> checkin(
      @RequestHeader("X-Wx-Openid") String openid,
      @Valid @RequestBody EmotionCheckinRequest request) {
    UserEntity user = currentUserService.requireUserByOpenid(openid);
    EmotionCheckinEntity checkin = new EmotionCheckinEntity();
    checkin.setUserId(user.getId());
    checkin.setSessionId(request.getSessionId());
    checkin.setEmotion(request.getEmotion());
    checkin.setIntensity(request.getIntensity());
    checkin.setScene(resolveText(request.getScene(), "手动记录"));
    checkin.setNote(request.getNote());
    checkin.setSource(resolveText(request.getSource(), "MANUAL"));
    checkin.setCreatedAt(Instant.now());
    EmotionCheckinEntity saved = checkinRepository.saveAndFlush(checkin);
    log.info("emotion_checkin_saved id={} userId={} sessionId={} emotion={} intensity={}", saved.getId(), saved.getUserId(), saved.getSessionId(), saved.getEmotion(), saved.getIntensity());

    Map<String, Object> data = new LinkedHashMap<String, Object>();
    data.put("id", saved.getId());
    data.put("userId", saved.getUserId());
    data.put("sessionId", saved.getSessionId());
    data.put("emotion", saved.getEmotion());
    data.put("intensity", saved.getIntensity());
    data.put("scene", saved.getScene());
    data.put("note", saved.getNote());
    data.put("source", saved.getSource());
    data.put("createdAt", saved.getCreatedAt());
    data.put("avatarState", "happy");
    return ApiResponse.ok(data);
  }

  @GetMapping("/summary")
  public ApiResponse<Map<String, Object>> summary(
      @RequestHeader("X-Wx-Openid") String openid,
      @RequestParam(defaultValue = "this_week") String range) {
    UserEntity user = currentUserService.requireUserByOpenid(openid);
    LocalDate today = LocalDate.now(DEFAULT_ZONE);
    LocalDate weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    LocalDate weekEnd = weekStart.plusDays(7);
    List<EmotionCheckinEntity> checkins = checkinRepository.findByUserIdAndCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtAsc(
        user.getId(),
        weekStart.atStartOfDay(DEFAULT_ZONE).toInstant(),
        weekEnd.atStartOfDay(DEFAULT_ZONE).toInstant());
    List<Integer> values = calculateWeeklyValues(checkins, weekStart);

    Map<String, Object> data = new LinkedHashMap<String, Object>();
    data.put("range", range);
    data.put("weekStart", weekStart.toString());
    data.put("weekEnd", weekEnd.minusDays(1).toString());
    data.put("days", WEEK_DAYS);
    data.put("values", values);
    data.put("checkinCount", checkins.size());
    data.put("insight", buildInsight(values, checkins.size()));
    data.put("date", today.toString());
    return ApiResponse.ok(data);
  }

  private List<Integer> calculateWeeklyValues(List<EmotionCheckinEntity> checkins, LocalDate weekStart) {
    int[] sums = new int[7];
    int[] counts = new int[7];
    for (EmotionCheckinEntity checkin : checkins) {
      LocalDate checkinDate = checkin.getCreatedAt().atZone(DEFAULT_ZONE).toLocalDate();
      int index = (int) (checkinDate.toEpochDay() - weekStart.toEpochDay());
      if (index >= 0 && index < 7 && checkin.getIntensity() != null) {
        sums[index] += checkin.getIntensity();
        counts[index]++;
      }
    }
    List<Integer> values = new ArrayList<Integer>();
    for (int index = 0; index < 7; index++) {
      values.add(counts[index] == 0 ? 0 : Math.round((float) sums[index] / counts[index]));
    }
    return values;
  }

  private String buildInsight(List<Integer> values, int checkinCount) {
    if (checkinCount == 0) {
      return "本周还没有情绪记录。可以先从今天开始，给当下的感受一个名字。";
    }
    int maxValue = 0;
    int maxIndex = 0;
    int total = 0;
    int activeDays = 0;
    for (int index = 0; index < values.size(); index++) {
      int value = values.get(index);
      if (value > 0) {
        total += value;
        activeDays++;
      }
      if (value > maxValue) {
        maxValue = value;
        maxIndex = index;
      }
    }
    int average = activeDays == 0 ? 0 : Math.round((float) total / activeDays);
    return "本周已记录" + checkinCount + "次，平均强度" + average + "/10；周" + WEEK_DAYS.get(maxIndex) + "最明显。";
  }

  private String resolveText(String value, String fallback) {
    if (value == null || value.trim().isEmpty()) {
      return fallback;
    }
    return value.trim();
  }

  public static class EmotionCheckinRequest {
    @NotNull
    private Long sessionId;
    @NotBlank
    private String emotion;
    @Min(1)
    @Max(10)
    private int intensity;
    private String scene;
    private String note;
    private String source;

    public Long getSessionId() { return sessionId; }
    public String getEmotion() { return emotion; }
    public int getIntensity() { return intensity; }
    public String getScene() { return scene; }
    public String getNote() { return note; }
    public String getSource() { return source; }
    public void setSessionId(Long sessionId) { this.sessionId = sessionId; }
    public void setEmotion(String emotion) { this.emotion = emotion; }
    public void setIntensity(int intensity) { this.intensity = intensity; }
    public void setScene(String scene) { this.scene = scene; }
    public void setNote(String note) { this.note = note; }
    public void setSource(String source) { this.source = source; }
  }
}
