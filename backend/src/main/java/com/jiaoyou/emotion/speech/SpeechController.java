package com.jiaoyou.emotion.speech;

import com.jiaoyou.emotion.common.ApiResponse;
import com.jiaoyou.emotion.user.CurrentUserService;
import java.util.Map;
import javax.validation.Valid;
import javax.validation.constraints.NotBlank;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/speech")
public class SpeechController {
  private static final Logger log = LoggerFactory.getLogger(SpeechController.class);

  private final SpeechWorkerClient speechWorkerClient;
  private final CurrentUserService currentUserService;

  public SpeechController(SpeechWorkerClient speechWorkerClient, CurrentUserService currentUserService) {
    this.speechWorkerClient = speechWorkerClient;
    this.currentUserService = currentUserService;
  }

  @PostMapping(value = "/asr", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ApiResponse<Map<String, Object>> asr(
      @RequestHeader("X-Wx-Openid") String openid,
      @RequestPart("file") MultipartFile file,
      @RequestParam(value = "filename", required = false) String filename) {
    currentUserService.requireUserByOpenid(openid);
    log.info("speech_asr_upload filename={} originalFilename={} size={} contentType={}", filename, file.getOriginalFilename(), file.getSize(), file.getContentType());

    Map<String, Object> data = speechWorkerClient.asr(file, filename);
    log.info("speech_asr_result provider={} textLength={} message={} audioBytes={} segmentCount={}",
        data.get("provider"),
        data.get("text") == null ? 0 : data.get("text").toString().length(),
        data.get("message"),
        data.get("audioBytes"),
        data.get("segmentCount"));

    return ApiResponse.ok(data);
  }

  @PostMapping("/tts")
  public ApiResponse<Map<String, Object>> tts(
      @RequestHeader("X-Wx-Openid") String openid,
      @Valid @RequestBody TtsRequest request) {
    currentUserService.requireUserByOpenid(openid);
    Map<String, Object> data = speechWorkerClient.tts(request.getText());
    Object filename = data.get("filename");
    if (filename != null && StringUtils.hasText(filename.toString())) {
      data.put("audioUrl", "/api/v1/speech/files/" + filename.toString());
    }
    return ApiResponse.ok(data);
  }

  @GetMapping("/files/{filename:.+}")
  public ResponseEntity<byte[]> file(
      @RequestHeader("X-Wx-Openid") String openid,
      @PathVariable String filename) {
    currentUserService.requireUserByOpenid(openid);
    if (!filename.matches("[A-Za-z0-9._-]+") || filename.contains("..")) {
      return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new byte[0]);
    }

    ResponseEntity<byte[]> workerResponse = speechWorkerClient.downloadSpeechFile(filename);
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.parseMediaType("audio/mpeg"));
    headers.setCacheControl("private, max-age=3600");
    if (workerResponse.getHeaders().getContentLength() >= 0) {
      headers.setContentLength(workerResponse.getHeaders().getContentLength());
    }
    return new ResponseEntity<byte[]>(workerResponse.getBody(), headers, workerResponse.getStatusCode());
  }

  public static class TtsRequest {
    @NotBlank
    private String text;
    public String getText() { return text; }
    public void setText(String text) { this.text = text; }
  }
}
