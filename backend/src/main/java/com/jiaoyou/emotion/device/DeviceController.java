package com.jiaoyou.emotion.device;

import com.jiaoyou.emotion.common.ApiResponse;
import java.util.List;
import java.util.Map;
import javax.validation.Valid;
import javax.validation.constraints.NotBlank;
import com.jiaoyou.emotion.user.CurrentUserService;
import com.jiaoyou.emotion.user.UserEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/devices")
public class DeviceController {
  private final DeviceBindingService deviceBindingService;
  private final CurrentUserService currentUserService;

  public DeviceController(DeviceBindingService deviceBindingService, CurrentUserService currentUserService) {
    this.deviceBindingService = deviceBindingService;
    this.currentUserService = currentUserService;
  }

  @GetMapping
  public ApiResponse<List<Map<String, Object>>> list(@RequestHeader(value = "X-Wx-Openid", required = false) String openid) {
    UserEntity user = currentUserService.requireUserByOpenid(openid);
    return ApiResponse.ok(deviceBindingService.listUserDevices(user.getId()));
  }

  @PostMapping("/bind")
  public ApiResponse<Map<String, Object>> bind(
      @RequestHeader(value = "X-Wx-Openid", required = false) String openid,
      @Valid @RequestBody BindDeviceRequest request) {
    UserEntity user = currentUserService.requireUserByOpenid(openid);
    return ApiResponse.ok(deviceBindingService.bindByCode(user.getId(), request.getCode(), request.getName()));
  }

  public static class BindDeviceRequest {
    @NotBlank
    private String code;
    private String name;

    public String getCode() { return code; }
    public String getName() { return name; }
    public void setCode(String code) { this.code = code; }
    public void setName(String name) { this.name = name; }
  }
}
