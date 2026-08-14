package com.jiaoyou.emotion.reminder;

import com.jiaoyou.emotion.common.ApiResponse;
import com.jiaoyou.emotion.device.DeviceBindingService;
import com.jiaoyou.emotion.user.CurrentUserService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/reminders")
public class ReminderController {
  private final ReminderService reminderService;
  private final CurrentUserService currentUserService;
  private final DeviceBindingService deviceBindingService;

  public ReminderController(ReminderService reminderService, CurrentUserService currentUserService,
      DeviceBindingService deviceBindingService) {
    this.reminderService = reminderService;
    this.currentUserService = currentUserService;
    this.deviceBindingService = deviceBindingService;
  }

  @GetMapping
  public ApiResponse<List<Map<String, Object>>> list(@RequestHeader("X-Wx-Openid") String openid) {
    Long userId = currentUserService.requireUserByOpenid(openid).getId();
    List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
    for (ReminderEntity r : reminderService.upcoming(userId)) {
      out.add(toMap(r));
    }
    return ApiResponse.ok(out);
  }

  @PostMapping("/from-text")
  public ApiResponse<Map<String, Object>> fromText(
      @RequestHeader("X-Wx-Openid") String openid,
      @RequestBody FromTextRequest req) {
    Long userId = currentUserService.requireUserByOpenid(openid).getId();
    if (req.getDeviceId() == null || !ownsDevice(userId, req.getDeviceId())) {
      throw new IllegalArgumentException("设备未绑定或无权访问");
    }
    String reply = reminderService.extractAndCreate(userId, req.getDeviceId(), req.getText());
    Map<String, Object> data = new LinkedHashMap<String, Object>();
    data.put("reply", reply);
    return ApiResponse.ok(data);
  }

  @PostMapping("/{id}/cancel")
  public ApiResponse<Map<String, Object>> cancel(@RequestHeader("X-Wx-Openid") String openid, @PathVariable Long id) {
    Long userId = currentUserService.requireUserByOpenid(openid).getId();
    reminderService.cancel(id, userId);
    return ApiResponse.ok(okMap());
  }

  @PostMapping("/{id}/done")
  public ApiResponse<Map<String, Object>> done(@RequestHeader("X-Wx-Openid") String openid, @PathVariable Long id) {
    Long userId = currentUserService.requireUserByOpenid(openid).getId();
    reminderService.done(id, userId);
    return ApiResponse.ok(okMap());
  }

  @DeleteMapping("/{id}")
  public ApiResponse<Map<String, Object>> delete(@RequestHeader("X-Wx-Openid") String openid, @PathVariable Long id) {
    Long userId = currentUserService.requireUserByOpenid(openid).getId();
    reminderService.delete(id, userId);
    return ApiResponse.ok(okMap());
  }

  private boolean ownsDevice(Long userId, String deviceId) {
    List<Map<String, Object>> devs = deviceBindingService.listUserDevices(userId);
    for (Map<String, Object> d : devs) {
      if (deviceId.equals(String.valueOf(d.get("deviceId")))) {
        return true;
      }
    }
    return false;
  }

  private Map<String, Object> toMap(ReminderEntity r) {
    Map<String, Object> m = new LinkedHashMap<String, Object>();
    m.put("id", r.getId());
    m.put("deviceId", r.getDeviceId());
    m.put("content", r.getContent());
    m.put("fireAt", r.getFireAt());
    m.put("repeatRule", r.getRepeatRule());
    m.put("status", r.getStatus());
    m.put("source", r.getSource());
    m.put("createdAt", r.getCreatedAt());
    return m;
  }

  private Map<String, Object> okMap() {
    Map<String, Object> m = new LinkedHashMap<String, Object>();
    m.put("ok", true);
    return m;
  }

  public static class FromTextRequest {
    private String deviceId;
    private String text;
    public String getDeviceId() { return deviceId; }
    public String getText() { return text; }
    public void setDeviceId(String deviceId) { this.deviceId = deviceId; }
    public void setText(String text) { this.text = text; }
  }
}
