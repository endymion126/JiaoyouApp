package com.jiaoyou.emotion.device;

import com.jiaoyou.emotion.llm.ZhipuVisionGateway;
import java.util.Base64;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/xiaozhi/vision")
public class XiaozhiVisionController {
  private static final Logger log = LoggerFactory.getLogger(XiaozhiVisionController.class);
  private static final long MAX_IMAGE_BYTES = 5L * 1024 * 1024;

  private final DeviceBindingService deviceBindingService;
  private final ZhipuVisionGateway visionGateway;

  public XiaozhiVisionController(DeviceBindingService deviceBindingService, ZhipuVisionGateway visionGateway) {
    this.deviceBindingService = deviceBindingService;
    this.visionGateway = visionGateway;
  }

  @PostMapping(value = "/explain", produces = MediaType.TEXT_PLAIN_VALUE)
  public ResponseEntity<String> explain(
      @RequestHeader(value = "Device-Id", required = false) String deviceId,
      @RequestHeader(value = "Authorization", required = false) String authorization,
      @RequestParam("question") String question,
      @RequestParam("file") MultipartFile image) {
    if (!StringUtils.hasText(deviceId) || !deviceBindingService.validateToken(authorization, deviceId)) {
      log.warn("vision_auth_failed deviceId={}", deviceId);
      return ResponseEntity.status(401).contentType(MediaType.TEXT_PLAIN).body("无效的认证token或token已过期");
    }
    if (image == null || image.isEmpty()) {
      return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body("图片数据为空");
    }
    if (image.getSize() > MAX_IMAGE_BYTES) {
      return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body("图片太大，请靠近后重试");
    }
    try {
      String base64 = Base64.getEncoder().encodeToString(image.getBytes());
      String result = visionGateway.describe(question, base64);
      log.info("vision_explain deviceId={} questionLen={} resultLen={}", deviceId,
          question == null ? 0 : question.length(), result == null ? 0 : result.length());
      return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(result);
    } catch (Exception ex) {
      log.warn("vision_explain_failed deviceId={} error={}", deviceId, ex.toString());
      return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body("拍照识别失败，请稍后重试");
    }
  }
}