package com.jiaoyou.emotion.auth;

import com.jiaoyou.emotion.common.ApiResponse;
import com.jiaoyou.emotion.user.CurrentUserService;
import com.jiaoyou.emotion.user.UserEntity;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.validation.Valid;
import javax.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth/wechat")
public class WechatAuthController {
  private final WechatOpenidClient wechatOpenidClient;
  private final CurrentUserService currentUserService;

  public WechatAuthController(WechatOpenidClient wechatOpenidClient, CurrentUserService currentUserService) {
    this.wechatOpenidClient = wechatOpenidClient;
    this.currentUserService = currentUserService;
  }

  @PostMapping("/login")
  public ApiResponse<Map<String, Object>> login(@Valid @RequestBody WechatLoginRequest request) {
    String openid = wechatOpenidClient.fetchOpenid(request.getCode());
    UserEntity user = currentUserService.requireUserByOpenid(openid);
    Map<String, Object> data = new LinkedHashMap<String, Object>();
    data.put("openid", openid);
    data.put("userId", user.getId());
    data.put("nickname", user.getNickname());
    return ApiResponse.ok(data);
  }

  public static class WechatLoginRequest {
    @NotBlank
    private String code;

    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
  }
}
