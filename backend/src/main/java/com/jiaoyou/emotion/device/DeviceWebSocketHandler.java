package com.jiaoyou.emotion.device;

import java.nio.ByteBuffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;

@Component
public class DeviceWebSocketHandler extends AbstractWebSocketHandler {
  private static final Logger log = LoggerFactory.getLogger(DeviceWebSocketHandler.class);

  @Override
  public void afterConnectionEstablished(WebSocketSession session) throws Exception {
    log.info("device_ws_connected sessionId={}", session.getId());
    session.sendMessage(new TextMessage("{\"type\":\"connected\",\"payload\":{\"message\":\"device channel ready\"}}"));
  }

  @Override
  protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
    String payload = message.getPayload();
    if (payload.contains("audio_end")) {
      session.sendMessage(new TextMessage("{\"type\":\"asr_result\",\"payload\":{\"text\":\"今天有点想聊聊。\"}}"));
      session.sendMessage(new TextMessage("{\"type\":\"assistant_reply\",\"payload\":{\"text\":\"我在呢。想聊轻松一点，还是想说说今天发生了什么？\",\"avatarState\":\"comforting\"}}"));
      session.sendMessage(new TextMessage("{\"type\":\"tts_start\",\"payload\":{\"format\":\"mp3\",\"sampleRate\":16000}}"));
      session.sendMessage(new TextMessage("{\"type\":\"tts_end\",\"payload\":{\"durationMs\":2600}}"));
      return;
    }
    session.sendMessage(new TextMessage("{\"type\":\"ack\",\"payload\":{\"received\":true}}"));
  }

  @Override
  protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) {
    ByteBuffer payload = message.getPayload();
    log.debug("device_audio_chunk sessionId={} bytes={}", session.getId(), payload.remaining());
  }

  @Override
  public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
    log.info("device_ws_closed sessionId={} status={}", session.getId(), status);
  }
}
