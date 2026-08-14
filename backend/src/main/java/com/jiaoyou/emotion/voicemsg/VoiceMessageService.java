package com.jiaoyou.emotion.voicemsg;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jiaoyou.emotion.speech.SpeechWorkerClient;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

@Service
public class VoiceMessageService {
  private static final Logger log = LoggerFactory.getLogger(VoiceMessageService.class);
  private static final String DEVICE_TO_APP = "DEVICE_TO_APP";
  private static final String APP_TO_DEVICE = "APP_TO_DEVICE";
  private static final String UNREAD = "UNREAD";
  private static final String READ = "READ";
  private static final String NOTIFIED = "NOTIFIED";

  private final VoiceMessageRepository repository;
  private final SpeechWorkerClient speechWorkerClient;
  private final ObjectMapper objectMapper;

  public VoiceMessageService(VoiceMessageRepository repository, SpeechWorkerClient speechWorkerClient, ObjectMapper objectMapper) {
    this.repository = repository;
    this.speechWorkerClient = speechWorkerClient;
    this.objectMapper = objectMapper;
  }

  @Transactional
  public String fromDeviceTurn(Long userId, String deviceId, String argumentsJson, List<byte[]> opusFrames) {
    Map<String, Object> args = parseArgs(argumentsJson);
    String content = str(args.get("content"));
    if (!StringUtils.hasText(content)) {
      content = "（语音留言）";
    }
    if (opusFrames == null || opusFrames.isEmpty()) {
      return "未捕获到语音，留言未发送。";
    }
    List<String> encoded = new ArrayList<String>();
    for (byte[] f : opusFrames) {
      encoded.add(Base64.getEncoder().encodeToString(f));
    }
    Map<String, Object> saved = speechWorkerClient.saveOpusFrames(encoded);
    String filename = saved == null ? null : str(saved.get("filename"));
    if (!StringUtils.hasText(filename)) {
      return "语音保存失败，留言未发送。";
    }
    VoiceMessageEntity vm = new VoiceMessageEntity();
    vm.setUserId(userId);
    vm.setDeviceId(deviceId);
    vm.setDirection(DEVICE_TO_APP);
    vm.setAudioFile(filename);
    vm.setAudioFormat("wav");
    vm.setAsrText(content);
    Object dur = saved.get("durationMs");
    vm.setDurationMs(dur instanceof Number ? ((Number) dur).intValue() : 0);
    vm.setStatus(UNREAD);
    vm.setCreatedAt(Instant.now());
    vm = repository.save(vm);
    log.info("voice_message_created id={} userId={} deviceId={} text={}", vm.getId(), userId, deviceId, content);
    return "已把语音留言发给小程序：" + content + "。";
  }

  public List<VoiceMessageEntity> list(Long userId, String direction, Instant since) {
    List<VoiceMessageEntity> all;
    if (StringUtils.hasText(direction)) {
      all = repository.findByUserIdAndDirectionOrderByCreatedAtDesc(userId, direction);
    } else {
      all = repository.findByUserIdOrderByCreatedAtDesc(userId);
    }
    if (since == null) {
      return all;
    }
    List<VoiceMessageEntity> out = new ArrayList<VoiceMessageEntity>();
    for (VoiceMessageEntity vm : all) {
      if (vm.getCreatedAt() != null && !vm.getCreatedAt().isBefore(since)) {
        out.add(vm);
      }
    }
    return out;
  }

  public long unreadCount(Long userId) {
    return repository.countByUserIdAndDirectionAndStatus(userId, DEVICE_TO_APP, UNREAD);
  }

  @Transactional
  public boolean markRead(Long id, Long userId) {
    Optional<VoiceMessageEntity> opt = repository.findByIdAndUserId(id, userId);
    if (!opt.isPresent()) {
      return false;
    }
    VoiceMessageEntity vm = opt.get();
    if (UNREAD.equals(vm.getStatus())) {
      vm.setStatus(READ);
      vm.setReadAt(Instant.now());
      repository.save(vm);
    }
    return true;
  }

  @Transactional
  public VoiceMessageEntity createFromAppUpload(Long userId, String deviceId, MultipartFile file) {
    Map<String, Object> result = speechWorkerClient.asr(file, file.getOriginalFilename());
    String text = str(result.get("text"));
    if (!StringUtils.hasText(text)) {
      text = "（语音留言）";
    }
    String filename = str(result.get("filename"));
    if (!StringUtils.hasText(filename)) {
      throw new IllegalStateException("语音识别服务异常，留言未保存。");
    }
    VoiceMessageEntity vm = new VoiceMessageEntity();
    vm.setUserId(userId);
    vm.setDeviceId(deviceId);
    vm.setDirection(APP_TO_DEVICE);
    vm.setAudioFile(filename);
    String fmt = str(result.get("audioFormat"));
    vm.setAudioFormat(StringUtils.hasText(fmt) ? fmt : "wav");
    vm.setAsrText(text);
    Object dur = result.get("durationMs");
    vm.setDurationMs(dur instanceof Number ? ((Number) dur).intValue() : 0);
    vm.setStatus(UNREAD);
    vm.setCreatedAt(Instant.now());
    vm = repository.save(vm);
    log.info("voice_message_from_app id={} userId={} deviceId={} text={}", vm.getId(), userId, deviceId, text);
    return vm;
  }

  @Transactional
  public List<VoiceMessageEntity> findNewlyArrivedAndNotify(Long userId) {
    List<VoiceMessageEntity> newly = repository.findByUserIdAndDirectionAndStatusOrderByCreatedAtAsc(userId, APP_TO_DEVICE, UNREAD);
    Instant now = Instant.now();
    for (VoiceMessageEntity vm : newly) {
      vm.setStatus(NOTIFIED);
      repository.save(vm);
    }
    if (!newly.isEmpty()) {
      log.info("voice_message_newly_notified userId={} count={}", userId, newly.size());
    }
    return newly;
  }

  public List<VoiceMessageEntity> findUnplayedToDevice(Long userId) {
    return repository.findByUserIdAndDirectionAndStatusInOrderByCreatedAtAsc(userId, APP_TO_DEVICE, Arrays.asList(UNREAD, NOTIFIED));
  }

  public String formatMessagesForPlayback(List<VoiceMessageEntity> list) {
    StringBuilder sb = new StringBuilder();
    for (VoiceMessageEntity vm : list) {
      String t = vm.getAsrText();
      if (!StringUtils.hasText(t)) {
        t = "（无文字内容）";
      }
      sb.append("小程序留言：").append(t).append("。");
    }
    return sb.toString();
  }

  @Transactional
  public void markReadList(List<VoiceMessageEntity> list) {
    for (VoiceMessageEntity vm : list) {
      if (UNREAD.equals(vm.getStatus()) || NOTIFIED.equals(vm.getStatus())) {
        vm.setStatus(READ);
        vm.setReadAt(Instant.now());
        repository.save(vm);
      }
    }
  }

  public String getAudioFilename(Long id, Long userId) {
    Optional<VoiceMessageEntity> opt = repository.findByIdAndUserId(id, userId);
    return opt.isPresent() ? opt.get().getAudioFile() : null;
  }

  public String getAudioFormat(Long id, Long userId) {
    Optional<VoiceMessageEntity> opt = repository.findByIdAndUserId(id, userId);
    return opt.isPresent() ? opt.get().getAudioFormat() : null;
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

  public static Map<String, Object> sendVoiceMessageSchema() {
    Map<String, Object> props = new LinkedHashMap<String, Object>();
    Map<String, Object> content = new LinkedHashMap<String, Object>();
    content.put("type", "string");
    content.put("description", "留言正文内容");
    props.put("content", content);
    Map<String, Object> schema = new LinkedHashMap<String, Object>();
    schema.put("type", "object");
    schema.put("properties", props);
    schema.put("required", Arrays.asList("content"));
    return schema;
  }
}
