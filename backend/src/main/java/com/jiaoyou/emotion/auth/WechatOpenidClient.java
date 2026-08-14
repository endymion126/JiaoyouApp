package com.jiaoyou.emotion.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

@Component
public class WechatOpenidClient {
  private final String appid;
  private final String secret;
  private final String mockOpenid;
  private final RestTemplate restTemplate;

  public WechatOpenidClient(
      @Value("${wechat.mp.appid:}") String appid,
      @Value("${wechat.mp.secret:}") String secret,
      @Value("${wechat.mp.mock-openid:dev-openid-local}") String mockOpenid) {
    this.appid = appid;
    this.secret = secret;
    this.mockOpenid = mockOpenid;
    this.restTemplate = new RestTemplate();
  }

  public String fetchOpenid(String code) {
    if (!StringUtils.hasText(appid) || !StringUtils.hasText(secret)) {
      return mockOpenid;
    }
    String url = "https://api.weixin.qq.com/sns/jscode2session?appid=" + appid
        + "&secret=" + secret
        + "&js_code=" + code
        + "&grant_type=authorization_code";
    WechatSessionResponse response = restTemplate.getForObject(url, WechatSessionResponse.class);
    if (response == null || !StringUtils.hasText(response.getOpenid())) {
      throw new IllegalArgumentException(response != null && StringUtils.hasText(response.getErrmsg()) ? response.getErrmsg() : "微信登录失败");
    }
    return response.getOpenid();
  }

  public static class WechatSessionResponse {
    private String openid;
    @JsonProperty("session_key")
    private String sessionKey;
    private Integer errcode;
    private String errmsg;

    public String getOpenid() { return openid; }
    public String getSessionKey() { return sessionKey; }
    public Integer getErrcode() { return errcode; }
    public String getErrmsg() { return errmsg; }
    public void setOpenid(String openid) { this.openid = openid; }
    public void setSessionKey(String sessionKey) { this.sessionKey = sessionKey; }
    public void setErrcode(Integer errcode) { this.errcode = errcode; }
    public void setErrmsg(String errmsg) { this.errmsg = errmsg; }
  }
}
