package com.jiaoyou.emotion.config;

import com.jiaoyou.emotion.device.DeviceWebSocketHandler;
import com.jiaoyou.emotion.device.XiaozhiWebSocketHandler;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {
  private final DeviceWebSocketHandler deviceWebSocketHandler;
  private final XiaozhiWebSocketHandler xiaozhiWebSocketHandler;

  public WebSocketConfig(DeviceWebSocketHandler deviceWebSocketHandler, XiaozhiWebSocketHandler xiaozhiWebSocketHandler) {
    this.deviceWebSocketHandler = deviceWebSocketHandler;
    this.xiaozhiWebSocketHandler = xiaozhiWebSocketHandler;
  }

  @Override
  public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
    registry.addHandler(deviceWebSocketHandler, "/ws/v1/devices").setAllowedOrigins("*");
    registry.addHandler(xiaozhiWebSocketHandler, "/xiaozhi/v1/").setAllowedOrigins("*");
  }
}
