package com.jiaoyou.emotion.device;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/xiaozhi/ota")
public class XiaozhiOtaController {
  private final DeviceBindingService deviceBindingService;
  private final String websocketUrl;
  private final long activationTimeoutMs;

  public XiaozhiOtaController(
      DeviceBindingService deviceBindingService,
      @Value("${device.ota.websocket-url:ws://192.168.1.14:8080/xiaozhi/v1/}") String websocketUrl,
      @Value("${device.ota.activation-timeout-ms:600000}") long activationTimeoutMs) {
    this.deviceBindingService = deviceBindingService;
    this.websocketUrl = websocketUrl;
    this.activationTimeoutMs = activationTimeoutMs;
  }

  @GetMapping({"", "/"})
  public Map<String, Object> checkGet(@RequestHeader Map<String, String> headers) {
    return buildOtaResponse(headers, null);
  }

  @PostMapping({"", "/"})
  public Map<String, Object> checkPost(
      @RequestHeader Map<String, String> headers,
      @RequestBody(required = false) Map<String, Object> body) {
    return buildOtaResponse(headers, extractApplicationVersion(body));
  }

  @PostMapping("/activate")
  public ResponseEntity<Map<String, Object>> activate() {
    Map<String, Object> data = new LinkedHashMap<String, Object>();
    data.put("success", true);
    data.put("message", "activation accepted");
    return ResponseEntity.ok(data);
  }

  private Map<String, Object> buildOtaResponse(Map<String, String> headers, String reportedVersion) {
    String deviceId = firstHeader(headers, "device-id", "Device-Id");
    String clientId = firstHeader(headers, "client-id", "Client-Id");
    String userAgent = firstHeader(headers, "user-agent", "User-Agent");
    String userAgentVersion = parseFirmware(userAgent);
    DeviceEntity device = deviceBindingService.touchDevice(deviceId, userAgentVersion);
    boolean bound = deviceBindingService.findActiveBinding(device).isPresent();
    String token = deviceBindingService.createToken(device, clientId);

    Map<String, Object> root = new LinkedHashMap<String, Object>();
    if (!bound) {
      String code = deviceBindingService.createBindCode(device, clientId);
      Map<String, Object> activation = new LinkedHashMap<String, Object>();
      activation.put("message", "请在小程序设备页输入验证码绑定设备");
      activation.put("code", code);
      activation.put("timeout_ms", activationTimeoutMs);
      root.put("activation", activation);
    }

    Map<String, Object> websocket = new LinkedHashMap<String, Object>();
    websocket.put("url", websocketUrl);
    websocket.put("token", token);
    websocket.put("version", 1);
    root.put("websocket", websocket);

    Map<String, Object> serverTime = new LinkedHashMap<String, Object>();
    serverTime.put("timestamp", Instant.now().toEpochMilli());
    serverTime.put("timezone_offset", 480);
    root.put("server_time", serverTime);

    String firmwareVersion = StringUtils.hasText(reportedVersion) ? reportedVersion
        : StringUtils.hasText(userAgentVersion) ? userAgentVersion
        : (StringUtils.hasText(device.getFirmwareVersion()) ? device.getFirmwareVersion() : "1.0.0");
    Map<String, Object> firmware = new LinkedHashMap<String, Object>();
    firmware.put("version", firmwareVersion);
    firmware.put("url", "");
    root.put("firmware", firmware);
    return root;
  }

  @SuppressWarnings("unchecked")
  private String extractApplicationVersion(Map<String, Object> body) {
    if (body == null) {
      return null;
    }
    Object application = body.get("application");
    if (application instanceof Map) {
      Object version = ((Map<String, Object>) application).get("version");
      if (version != null) {
        return String.valueOf(version);
      }
    }
    return null;
  }

  private String firstHeader(Map<String, String> headers, String first, String second) {
    String value = headers.get(first);
    if (!StringUtils.hasText(value)) {
      value = headers.get(second);
    }
    return value;
  }

  private String parseFirmware(String userAgent) {
    if (!StringUtils.hasText(userAgent)) {
      return null;
    }
    int slash = userAgent.lastIndexOf('/');
    return slash >= 0 && slash < userAgent.length() - 1 ? userAgent.substring(slash + 1) : userAgent;
  }
}