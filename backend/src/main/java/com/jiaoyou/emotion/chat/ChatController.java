package com.jiaoyou.emotion.chat;

import com.jiaoyou.emotion.chat.ChatModels.ChatDailyHistoryResponse;
import com.jiaoyou.emotion.chat.ChatModels.ChatMessageResponse;
import com.jiaoyou.emotion.chat.ChatModels.ChatMessageItemResponse;
import com.jiaoyou.emotion.chat.ChatModels.ChatSessionResponse;
import com.jiaoyou.emotion.chat.ChatModels.CreateSessionRequest;
import com.jiaoyou.emotion.chat.ChatModels.DeleteDailyHistoryResponse;
import com.jiaoyou.emotion.chat.ChatModels.SendMessageRequest;
import com.jiaoyou.emotion.common.ApiResponse;
import com.jiaoyou.emotion.user.CurrentUserService;
import com.jiaoyou.emotion.user.UserEntity;
import javax.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/chat")
public class ChatController {
  private final ChatService chatService;
  private final CurrentUserService currentUserService;

  public ChatController(ChatService chatService, CurrentUserService currentUserService) {
    this.chatService = chatService;
    this.currentUserService = currentUserService;
  }

  @PostMapping("/sessions")
  public ApiResponse<ChatSessionResponse> createSession(
      @RequestHeader("X-Wx-Openid") String openid,
      @RequestBody(required = false) CreateSessionRequest request) {
    return ApiResponse.ok(chatService.createSession(currentUser(openid).getId(), request));
  }

  @GetMapping("/sessions")
  public ApiResponse<List<ChatSessionResponse>> listSessions(
      @RequestHeader("X-Wx-Openid") String openid,
      @RequestParam(name = "source", defaultValue = "APP") String source) {
    return ApiResponse.ok(chatService.listSessions(currentUser(openid).getId(), source));
  }

  @GetMapping("/sessions/{sessionId}/messages")
  public ApiResponse<List<ChatMessageItemResponse>> listMessages(
      @RequestHeader("X-Wx-Openid") String openid,
      @PathVariable Long sessionId) {
    return ApiResponse.ok(chatService.listMessages(currentUser(openid).getId(), sessionId));
  }

  @GetMapping("/devices/{deviceId}/messages")
  public ApiResponse<List<ChatMessageItemResponse>> listDeviceMessages(
      @RequestHeader("X-Wx-Openid") String openid,
      @PathVariable String deviceId,
      @RequestParam(name = "date", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
    return ApiResponse.ok(chatService.listDeviceMessages(currentUser(openid).getId(), deviceId, date));
  }

  @GetMapping("/history/day")
  public ApiResponse<ChatDailyHistoryResponse> getDailyHistory(
      @RequestHeader("X-Wx-Openid") String openid,
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
      @RequestParam(name = "source", defaultValue = "APP") String source) {
    return ApiResponse.ok(chatService.getDailyHistory(currentUser(openid).getId(), date, source));
  }

  @DeleteMapping("/history/day")
  public ApiResponse<DeleteDailyHistoryResponse> deleteDailyHistory(
      @RequestHeader("X-Wx-Openid") String openid,
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
      @RequestParam(name = "source", defaultValue = "APP") String source) {
    return ApiResponse.ok(chatService.deleteDailyHistory(currentUser(openid).getId(), date, source));
  }

  @PostMapping("/sessions/{sessionId}/messages")
  public ApiResponse<ChatMessageResponse> sendMessage(
      @RequestHeader("X-Wx-Openid") String openid,
      @PathVariable Long sessionId,
      @Valid @RequestBody SendMessageRequest request) {
    return ApiResponse.ok(chatService.sendMessage(currentUser(openid).getId(), sessionId, request));
  }

  private UserEntity currentUser(String openid) {
    return currentUserService.requireUserByOpenid(openid);
  }
}
