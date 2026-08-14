package com.jiaoyou.emotion.voicemsg;

import com.jiaoyou.emotion.common.ApiResponse;
import com.jiaoyou.emotion.speech.SpeechWorkerClient;
import com.jiaoyou.emotion.user.CurrentUserService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/voice-messages")
public class VoiceMessageController {
  private static final Logger log = LoggerFactory.getLogger(VoiceMessageController.class);
  private final VoiceMessageService voiceMessageService;
  private final CurrentUserService currentUserService;
  private final SpeechWorkerClient speechWorkerClient;

  public VoiceMessageController(VoiceMessageService voiceMessageService, CurrentUserService currentUserService,
      SpeechWorkerClient speechWorkerClient) {
    this.voiceMessageService = voiceMessageService;
    this.currentUserService = currentUserService;
    this.speechWorkerClient = speechWorkerClient;
  }

  @GetMapping
  public ApiResponse<List<Map<String, Object>>> list(
      @RequestHeader("X-Wx-Openid") String openid,
      @RequestParam(name = "direction", required = false) String direction,
      @RequestParam(name = "since", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant since) {
    Long userId = currentUserService.requireUserByOpenid(openid).getId();
    List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
    for (VoiceMessageEntity vm : voiceMessageService.list(userId, direction, since)) {
      out.add(toMap(vm));
    }
    return ApiResponse.ok(out);
  }

  @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ApiResponse<Map<String, Object>> create(@RequestHeader("X-Wx-Openid") String openid,
      @RequestParam("deviceId") String deviceId,
      @RequestParam("file") MultipartFile file) {
    Long userId = currentUserService.requireUserByOpenid(openid).getId();
    try {
      VoiceMessageEntity vm = voiceMessageService.createFromAppUpload(userId, deviceId, file);
      return ApiResponse.ok(toMap(vm));
    } catch (Exception ex) {
      log.warn("voice_message_upload_failed userId={} deviceId={} error={}", userId, deviceId, ex.toString());
      return ApiResponse.<Map<String, Object>>fail(ex.getMessage() == null ? "留言发送失败" : ex.getMessage());
    }
  }

  @GetMapping("/unread-count")
  public ApiResponse<Map<String, Object>> unreadCount(@RequestHeader("X-Wx-Openid") String openid) {
    Long userId = currentUserService.requireUserByOpenid(openid).getId();
    Map<String, Object> m = new LinkedHashMap<String, Object>();
    m.put("count", voiceMessageService.unreadCount(userId));
    m.put("direction", "DEVICE_TO_APP");
    return ApiResponse.ok(m);
  }

  @GetMapping("/{id}/audio")
  public ResponseEntity<byte[]> audio(@RequestHeader("X-Wx-Openid") String openid, @PathVariable Long id) {
    Long userId = currentUserService.requireUserByOpenid(openid).getId();
    String filename = voiceMessageService.getAudioFilename(id, userId);
    if (filename == null) {
      return ResponseEntity.notFound().build();
    }
    String fmt = voiceMessageService.getAudioFormat(id, userId);
    ResponseEntity<byte[]> resp = speechWorkerClient.downloadSpeechFile(filename);
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.parseMediaType(resolveAudioMediaType(fmt)));
    headers.setCacheControl("private, max-age=3600");
    return new ResponseEntity<byte[]>(resp.getBody(), headers, resp.getStatusCode());
  }

  @PostMapping("/{id}/read")
  public ApiResponse<Map<String, Object>> read(@RequestHeader("X-Wx-Openid") String openid, @PathVariable Long id) {
    Long userId = currentUserService.requireUserByOpenid(openid).getId();
    voiceMessageService.markRead(id, userId);
    Map<String, Object> m = new LinkedHashMap<String, Object>();
    m.put("ok", true);
    return ApiResponse.ok(m);
  }

  private String resolveAudioMediaType(String fmt) {
    if (fmt != null && fmt.indexOf("mp3") >= 0) {
      return "audio/mpeg";
    }
    if (fmt != null && (fmt.indexOf("aac") >= 0 || fmt.indexOf("m4a") >= 0)) {
      return "audio/aac";
    }
    return "audio/wav";
  }

  private Map<String, Object> toMap(VoiceMessageEntity vm) {
    Map<String, Object> m = new LinkedHashMap<String, Object>();
    m.put("id", vm.getId());
    m.put("deviceId", vm.getDeviceId());
    m.put("direction", vm.getDirection());
    m.put("asrText", vm.getAsrText());
    m.put("durationMs", vm.getDurationMs());
    m.put("status", vm.getStatus());
    m.put("createdAt", vm.getCreatedAt());
    m.put("audioUrl", "/api/v1/voice-messages/" + vm.getId() + "/audio");
    return m;
  }
}
