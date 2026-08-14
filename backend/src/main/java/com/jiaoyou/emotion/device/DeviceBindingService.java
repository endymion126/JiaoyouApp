package com.jiaoyou.emotion.device;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class DeviceBindingService {
  private static final String ACTIVE = "ACTIVE";
  private static final String BOUND = "BOUND";
  private static final String UNBOUND = "UNBOUND";
  private static final String DEVICE_TYPE = "ESP32";
  private static final String BIND_PREFIX = "device:bind-code:";
  private static final String TOKEN_PREFIX = "device:token:";

  private final DeviceRepository deviceRepository;
  private final DeviceBindingRepository bindingRepository;
  private final StringRedisTemplate redisTemplate;
  private final SecureRandom secureRandom = new SecureRandom();
  private final long bindCodeTtlSeconds;
  private final long tokenTtlSeconds;

  public DeviceBindingService(
      DeviceRepository deviceRepository,
      DeviceBindingRepository bindingRepository,
      StringRedisTemplate redisTemplate,
      @Value("${device.ota.bind-code-ttl-seconds:600}") long bindCodeTtlSeconds,
      @Value("${device.ota.websocket-token-ttl-seconds:86400}") long tokenTtlSeconds) {
    this.deviceRepository = deviceRepository;
    this.bindingRepository = bindingRepository;
    this.redisTemplate = redisTemplate;
    this.bindCodeTtlSeconds = bindCodeTtlSeconds;
    this.tokenTtlSeconds = tokenTtlSeconds;
  }

  @Transactional
  public DeviceEntity touchDevice(String deviceId, String firmwareVersion) {
    String normalizedDeviceId = normalizeDeviceId(deviceId);
    Instant now = Instant.now();
    DeviceEntity device = deviceRepository.findByDeviceId(normalizedDeviceId).orElseGet(() -> {
      DeviceEntity created = new DeviceEntity();
      created.setDeviceId(normalizedDeviceId);
      created.setName("小暖设备 " + suffix(normalizedDeviceId));
      created.setDeviceType(DEVICE_TYPE);
      created.setDeviceTokenHash("dev-token-" + normalizedDeviceId);
      created.setStatus(UNBOUND);
      created.setCreatedAt(now);
      return created;
    });
    device.setFirmwareVersion(StringUtils.hasText(firmwareVersion) ? firmwareVersion : device.getFirmwareVersion());
    device.setUpdatedAt(now);
    return deviceRepository.save(device);
  }

  @Transactional(readOnly = true)
  public Optional<DeviceBindingEntity> findActiveBinding(DeviceEntity device) {
    return bindingRepository.findByDevicePkAndStatus(device.getId(), ACTIVE);
  }

  public String createBindCode(DeviceEntity device, String clientId) {
    for (int i = 0; i < 10; i++) {
      String code = String.format("%06d", secureRandom.nextInt(1000000));
      String key = BIND_PREFIX + code;
      Boolean created = redisTemplate.opsForValue().setIfAbsent(key, device.getDeviceId() + "|" + nullToEmpty(clientId), Duration.ofSeconds(bindCodeTtlSeconds));
      if (Boolean.TRUE.equals(created)) {
        return code;
      }
    }
    throw new IllegalStateException("无法生成设备验证码，请稍后重试");
  }

  public String createToken(DeviceEntity device, String clientId) {
    String token = java.util.UUID.randomUUID().toString().replace("-", "");
    redisTemplate.opsForValue().set(TOKEN_PREFIX + token, device.getDeviceId() + "|" + nullToEmpty(clientId), Duration.ofSeconds(tokenTtlSeconds));
    return token;
  }

  public boolean validateToken(String token, String deviceId) {
    if (!StringUtils.hasText(token)) {
      return true;
    }
    String normalized = token.startsWith("Bearer ") ? token.substring("Bearer ".length()) : token;
    String value = redisTemplate.opsForValue().get(TOKEN_PREFIX + normalized);
    return value == null || value.startsWith(normalizeDeviceId(deviceId) + "|");
  }

  @Transactional
  public Map<String, Object> bindByCode(Long userId, String code, String name) {
    if (!StringUtils.hasText(code) || code.trim().length() != 6) {
      throw new IllegalArgumentException("请输入 6 位设备验证码");
    }
    String key = BIND_PREFIX + code.trim();
    String value = redisTemplate.opsForValue().get(key);
    if (!StringUtils.hasText(value)) {
      throw new IllegalArgumentException("设备验证码不存在或已过期");
    }
    String deviceId = value.split("\\|", -1)[0];
    DeviceEntity device = touchDevice(deviceId, null);
    if (StringUtils.hasText(name)) {
      device.setName(name.trim());
    }
    device.setStatus(BOUND);
    device.setUpdatedAt(Instant.now());
    deviceRepository.save(device);

    Optional<DeviceBindingEntity> existing = bindingRepository.findByDevicePkAndStatus(device.getId(), ACTIVE);
    DeviceBindingEntity binding = existing.orElseGet(DeviceBindingEntity::new);
    binding.setUserId(userId);
    binding.setDevicePk(device.getId());
    binding.setStatus(ACTIVE);
    binding.setBoundAt(binding.getBoundAt() == null ? Instant.now() : binding.getBoundAt());
    bindingRepository.save(binding);
    redisTemplate.delete(key);
    return toDeviceMap(device, "BOUND");
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> listUserDevices(Long userId) {
    List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
    for (DeviceBindingEntity binding : bindingRepository.findByUserIdAndStatus(userId, ACTIVE)) {
      deviceRepository.findById(binding.getDevicePk()).ifPresent(device -> result.add(toDeviceMap(device, device.getStatus())));
    }
    return result;
  }

  private Map<String, Object> toDeviceMap(DeviceEntity device, String status) {
    Map<String, Object> data = new LinkedHashMap<String, Object>();
    data.put("id", device.getId());
    data.put("deviceId", device.getDeviceId());
    data.put("name", device.getName());
    data.put("status", status);
    data.put("battery", null);
    data.put("firmware", device.getFirmwareVersion());
    data.put("updatedAt", device.getUpdatedAt());
    return data;
  }

  private String normalizeDeviceId(String deviceId) {
    if (!StringUtils.hasText(deviceId)) {
      return "unknown-device";
    }
    return deviceId.trim().toLowerCase();
  }

  private String suffix(String value) {
    return value.length() <= 5 ? value : value.substring(value.length() - 5);
  }

  private String nullToEmpty(String value) {
    return value == null ? "" : value;
  }
}
