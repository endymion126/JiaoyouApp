package com.jiaoyou.emotion.device;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jiaoyou.emotion.chat.ChatModels.ChatMessageResponse;
import com.jiaoyou.emotion.chat.ChatModels.ChatSessionResponse;
import com.jiaoyou.emotion.chat.ChatModels.SendMessageRequest;
import com.jiaoyou.emotion.chat.ChatService;
import com.jiaoyou.emotion.speech.SpeechWorkerClient;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import com.jiaoyou.emotion.llm.LlmGateway;
import com.jiaoyou.emotion.llm.LlmGateway.ToolSpec;
import com.jiaoyou.emotion.llm.LlmGateway.ToolExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import com.jiaoyou.emotion.reminder.ReminderEntity;
import com.jiaoyou.emotion.reminder.ReminderService;
import com.jiaoyou.emotion.voicemsg.VoiceMessageEntity;
import com.jiaoyou.emotion.voicemsg.VoiceMessageService;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

@Component
public class XiaozhiWebSocketHandler extends AbstractWebSocketHandler {
  private static final Logger log = LoggerFactory.getLogger(XiaozhiWebSocketHandler.class);
  private static final int MAX_FRAMES = 800;
  private static final long FRAME_INTERVAL_MS = 60L;
  private static final double VAD_NOISE_ALPHA = 0.2;

  private final ObjectMapper objectMapper;
  private final DeviceBindingService deviceBindingService;
  private final SpeechWorkerClient speechWorkerClient;
  private final ChatService chatService;
  private final String wakeGreeting;
  private final long vadSilenceMs;
  private final double vadThreshold;
  private final long vadPollMs;
  private final long vadGraceMs;
  private final long bargeinGraceMs;
  private final int voiceConfirmTicks;
  private final long vadIdleTimeoutMs;
 private final int vadPacketSizeThreshold;
  private final double vadNoiseMultiplier;
  private final boolean idleCloseConnection;
  private final long heartbeatIntervalMs;
  private final long ttsLeadMs;
  private final String visionUrl;
  private final Map<String, DeviceSession> sessions = new ConcurrentHashMap<String, DeviceSession>();
  private final Map<String, DeviceSession> byDeviceId = new ConcurrentHashMap<String, DeviceSession>();
  private final ReminderService reminderService;
  private final VoiceMessageService voiceMessageService;
  private final ScheduledExecutorService vadScheduler;

  public XiaozhiWebSocketHandler(
      ObjectMapper objectMapper,
      DeviceBindingService deviceBindingService,
      SpeechWorkerClient speechWorkerClient,
      ChatService chatService,
      @Value("${device.wake-greeting:你好，我在听}") String wakeGreeting,
      @Value("${device.vad.silence-ms:1000}") long vadSilenceMs,
      @Value("${device.vad.threshold:250}") double vadThreshold,
      @Value("${device.vad.poll-ms:300}") long vadPollMs,
      @Value("${device.vad.grace-ms:1000}") long vadGraceMs,
      @Value("${device.vad.idle-timeout-ms:30000}") long vadIdleTimeoutMs,
     @Value("${device.vad.bargein-grace-ms:300}") long bargeinGraceMs,
      @Value("${device.vad.voice-confirm-ticks:2}") int voiceConfirmTicks,
      @Value("${device.vad.packet-size-threshold:18}") int vadPacketSizeThreshold,
      @Value("${device.vad.noise-multiplier:1.8}") double vadNoiseMultiplier,
      @Value("${device.vad.idle-close-connection:false}") boolean idleCloseConnection,
      @Value("${device.heartbeat-interval-ms:20000}") long heartbeatIntervalMs,
      @Value("${device.tts.lead-ms:350}") long ttsLeadMs,
      @Value("${speech.vad.scheduler-pool-size:8}") int vadSchedulerPoolSize,
      @Value("${device.vision.url:http://192.168.1.14:8080/xiaozhi/vision/explain}") String visionUrl,
      ReminderService reminderService,
      VoiceMessageService voiceMessageService) {
    this.objectMapper = objectMapper;
    this.deviceBindingService = deviceBindingService;
    this.speechWorkerClient = speechWorkerClient;
    this.chatService = chatService;
    this.reminderService = reminderService;
    this.voiceMessageService = voiceMessageService;
    this.wakeGreeting = wakeGreeting;
    this.vadSilenceMs = vadSilenceMs;
    this.vadThreshold = vadThreshold;
    this.vadPollMs = vadPollMs;
    this.vadGraceMs = vadGraceMs;
    this.bargeinGraceMs = bargeinGraceMs;
    this.voiceConfirmTicks = voiceConfirmTicks;
    this.vadPacketSizeThreshold = vadPacketSizeThreshold;
    this.vadNoiseMultiplier = vadNoiseMultiplier;
    this.vadIdleTimeoutMs = vadIdleTimeoutMs;
   this.visionUrl = visionUrl;
    this.idleCloseConnection = idleCloseConnection;
    this.heartbeatIntervalMs = heartbeatIntervalMs;
    this.ttsLeadMs = ttsLeadMs;
    this.vadScheduler = Executors.newScheduledThreadPool(vadSchedulerPoolSize, r -> {
      Thread t = new Thread(r, "xiaozhi-vad");
      t.setDaemon(true);
      return t;
    });
  }

  @Override
  public void afterConnectionEstablished(WebSocketSession session) {
    String deviceId = header(session, "Device-Id");
    String clientId = header(session, "Client-Id");
    String authorization = header(session, "Authorization");
    DeviceEntity device = deviceBindingService.touchDevice(deviceId, null);
    boolean bound = deviceBindingService.findActiveBinding(device).isPresent();
    boolean tokenValid = deviceBindingService.validateToken(authorization, device.getDeviceId());
    DeviceSession ds = new DeviceSession(device, clientId, bound && tokenValid);
    ds.session = new ConcurrentWebSocketSessionDecorator(session, 5000, 2 * 1024 * 1024);
    ds.authToken = authorization != null && authorization.startsWith("Bearer ") ? authorization.substring(7) : authorization;
    sessions.put(session.getId(), ds);
    byDeviceId.put(device.getDeviceId(), ds);
    log.info("xiaozhi_ws_connected sid={} deviceId={} bound={} tokenValid={}", session.getId(), device.getDeviceId(), bound, tokenValid);
    // 通道保活心跳：固件 120s 无下行数据会判定通道超时（protocol.cc kTimeoutSeconds），心跳维持 last_incoming_time_
    ds.heartbeatFuture = vadScheduler.scheduleAtFixedRate(() -> {
      try {
        if (ds.session != null && ds.session.isOpen()) {
          Map<String, Object> ping = new LinkedHashMap<String, Object>();
          ping.put("type", "ping");
          ping.put("session_id", ds.sessionId);
          sendJson(ds, ping);
        }
      } catch (Exception ignore) {
      }
    }, heartbeatIntervalMs, heartbeatIntervalMs, TimeUnit.MILLISECONDS);
  }

  @Override
  protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
    DeviceSession ds = sessions.get(session.getId());
    if (ds == null) {
      return;
    }
    Map<String, Object> json = objectMapper.readValue(message.getPayload(), new TypeReference<Map<String, Object>>() {});
    String type = stringValue(json.get("type"));
    if ("hello".equals(type)) {
      handleHello(ds, json);
      return;
    }
    if ("listen".equals(type)) {
      handleListen(ds, json);
      return;
    }
    if ("abort".equals(type)) {
      handleAbort(ds, stringValue(json.get("reason")));
      return;
    }
    if ("mcp".equals(type)) {
      handleMcp(ds, json);
    }
  }

  @Override
  protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) {
    DeviceSession ds = sessions.get(session.getId());
    if (ds == null) {
      return;
    }
    ByteBuffer payload = message.getPayload();
    byte[] bytes = new byte[payload.remaining()];
    payload.get(bytes);
    synchronized (ds) {
      if (ds.frames.size() < MAX_FRAMES) {
        ds.frames.add(bytes);
      }
    }
  }

  @Override
  public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
    DeviceSession ds = sessions.remove(session.getId());
    if (ds != null) {
      byDeviceId.remove(ds.device.getDeviceId());
      stopVad(ds);
      if (ds.heartbeatFuture != null) {
        ds.heartbeatFuture.cancel(false);
        ds.heartbeatFuture = null;
      }
      if (ds.mcpClient != null) {
        for (CompletableFuture<?> f : ds.mcpClient.pending.values()) {
          if (!f.isDone()) {
            f.cancel(true);
          }
        }
        ds.mcpClient.pending.clear();
      }
      ds.shutdown();
    }
    log.info("xiaozhi_ws_closed sid={} status={}", session.getId(), status);
  }

  private void handleListen(DeviceSession ds, Map<String, Object> json) {
    String state = stringValue(json.get("state"));
    log.info("xiaozhi_listen sid={} state={} bound={} frames={}", ds.sessionId, state, ds.bound, ds.frames.size());
    if ("start".equals(state)) {
      ds.aborted = false;
      ds.speaking = false;
      stopVad(ds);
      if (ds.bound) {
        startVad(ds);
      } else {
        ds.submit(() -> safeSpeak(ds, "binding", () -> speakBindingPrompt(ds)));
      }
      return;
    }
    if ("detect".equals(state)) {
      ds.aborted = false;
      ds.speaking = false;
      boolean reminderPrompt = Boolean.TRUE.equals(json.get("reminder_prompt"));
      boolean bargeinResume = ds.bargeinResume;
      ds.bargeinResume = false;
      stopVad(ds);
      if (!ds.bound) {
        ds.submit(() -> safeSpeak(ds, "binding", () -> speakBindingPrompt(ds)));
        return;
      }
      if (bargeinResume) {
        log.info("xiaozhi_detect_bargein_skip_greeting sid={}", ds.sessionId);
        startVad(ds);
        return;
      }
      if (reminderPrompt) {
        ds.submit(() -> safeSpeak(ds, "reminder_prompt", () -> handleReminderPrompt(ds)));
        return;
      }
      ds.submit(() -> safeSpeak(ds, "wake", () -> handleWake(ds)));
      return;
    }
    if ("stop".equals(state)) {
      stopVad(ds);
      if (!ds.bound) {
        ds.submit(() -> safeSpeak(ds, "binding", () -> speakBindingPrompt(ds)));
        return;
      }
      List<byte[]> snapshot;
      synchronized (ds) {
        if (ds.frames.isEmpty()) {
          sendStt(ds, "");
          return;
        }
        snapshot = new ArrayList<byte[]>(ds.frames);
        ds.frames.clear();
        ds.vadReadIndex = 0;
        ds.replying = true;
        ds.vadActive = false;
        ds.tListenEnd = System.currentTimeMillis();
        ds.tAsrDone = 0L;
        ds.tLlmFirstDelta = 0L;
        ds.tTtsFirstFrame = 0L;
      }
      ds.submit(() -> safeSpeak(ds, "reply", () -> speakReply(ds, snapshot)));
    }
  }

  private void handleAbort(DeviceSession ds, String reason) {
    synchronized (ds) {
      if (ds.aborted) {
        log.info("xiaozhi_abort_ignored sid={} reason={} already_aborted", ds.sessionId, reason);
        return;
      }
      ds.aborted = true;
      ds.speaking = false;
      ds.replying = false;
      ds.replyEpoch++;
      ds.frames.clear();
      ds.vadReadIndex = 0;
      ds.vadVoiceStarted = false;
      ds.bargeinResume = true;
    }
    log.info("xiaozhi_abort sid={} reason={}", ds.sessionId, reason);
    stopVad(ds);
    sendTtsState(ds, "stop", null);
  }

  @SuppressWarnings("unchecked")
  private void handleHello(DeviceSession ds, Map<String, Object> json) {
    sendJson(ds, hello(ds));
    Object features = json.get("features");
    if (features instanceof Map && Boolean.TRUE.equals(((Map<String, Object>) features).get("mcp"))) {
      ds.mcpClient = new McpClient();
      log.info("xiaozhi_mcp_supported sid={} -> initializing", ds.sessionId);
      sendMcpInitialize(ds);
      sendMcpToolsList(ds, null);
    }
  }

  @SuppressWarnings("unchecked")
  private void handleMcp(DeviceSession ds, Map<String, Object> json) {
    McpClient mc = ds.mcpClient;
    if (mc == null) {
      return;
    }
    Object payloadObj = json.get("payload");
    if (!(payloadObj instanceof Map)) {
      return;
    }
    Map<String, Object> payload = (Map<String, Object>) payloadObj;
    Object idObj = payload.get("id");
    int id = idObj instanceof Number ? ((Number) idObj).intValue() : 0;
    if (payload.containsKey("result")) {
      Object result = payload.get("result");
      if (id == 1) {
        log.info("xiaozhi_mcp_initialized sid={}", ds.sessionId);
      } else if (id == 2) {
        registerMcpTools(ds, result);
     } else if (mc.pending.containsKey(id)) {
       CompletableFuture<Map<String, Object>> fut = mc.pending.remove(id);
        log.info("[MCP_DEBUG] result_received id={} has_result={}", id, result != null);
       if (!fut.isDone()) {
         fut.complete((Map<String, Object>) result);
       }
      }
    } else if (payload.containsKey("error")) {
      Object error = payload.get("error");
      String msg = error instanceof Map ? String.valueOf(((Map<String, Object>) error).get("message")) : String.valueOf(error);
      log.warn("xiaozhi_mcp_error sid={} id={} error={}", ds.sessionId, id, msg);
      if (mc.pending.containsKey(id)) {
        CompletableFuture<Map<String, Object>> fut = mc.pending.remove(id);
        if (!fut.isDone()) {
          fut.completeExceptionally(new RuntimeException(msg));
        }
      }
    }
  }

  private void sendMcp(DeviceSession ds, Map<String, Object> payload) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("type", "mcp");
    root.put("session_id", ds.sessionId);
    root.put("payload", payload);
    sendJson(ds, root);
  }

  private void sendMcpInitialize(DeviceSession ds) {
    Map<String, Object> payload = new LinkedHashMap<String, Object>();
    payload.put("jsonrpc", "2.0");
    payload.put("id", 1);
    payload.put("method", "initialize");
    Map<String, Object> params = new LinkedHashMap<String, Object>();
    params.put("protocolVersion", "2024-11-05");
    Map<String, Object> capabilities = new LinkedHashMap<String, Object>();
    Map<String, Object> vision = new LinkedHashMap<String, Object>();
    vision.put("url", visionUrl);
    vision.put("token", ds.authToken != null ? ds.authToken : "");
    capabilities.put("vision", vision);
    params.put("capabilities", capabilities);    Map<String, Object> clientInfo = new LinkedHashMap<String, Object>();
    clientInfo.put("name", "JiaoyouBackend");
    clientInfo.put("version", "1.0.0");
    params.put("clientInfo", clientInfo);
    payload.put("params", params);
    sendMcp(ds, payload);
  }

  private void sendMcpToolsList(DeviceSession ds, String cursor) {
    Map<String, Object> payload = new LinkedHashMap<String, Object>();
    payload.put("jsonrpc", "2.0");
    payload.put("id", 2);
    payload.put("method", "tools/list");
    if (cursor != null) {
      Map<String, Object> params = new LinkedHashMap<String, Object>();
      params.put("cursor", cursor);
      payload.put("params", params);
    }
    sendMcp(ds, payload);
  }

  @SuppressWarnings("unchecked")
  private void registerMcpTools(DeviceSession ds, Object result) {
    if (ds.mcpClient == null || !(result instanceof Map)) {
      return;
    }
    Map<String, Object> resultMap = (Map<String, Object>) result;
    Object toolsObj = resultMap.get("tools");
    if (!(toolsObj instanceof List)) {
      return;
    }
    List<?> toolsList = (List<?>) toolsObj;
    for (Object item : toolsList) {
      if (!(item instanceof Map)) {
        continue;
      }
      Map<String, Object> tool = (Map<String, Object>) item;
      String name = stringValue(tool.get("name"));
      if (name == null) {
        continue;
      }
     String sanitized = sanitizeToolName(name);
     Object schemaObj = tool.get("inputSchema");
     Map<String, Object> schema = schemaObj instanceof Map ? (Map<String, Object>) schemaObj : new LinkedHashMap<String, Object>();
      String toolDesc = stringValue(tool.get("description"));
      if (toolDesc != null && toolDesc.length() > 80) {
        toolDesc = toolDesc.substring(0, 80);
      }
      ds.mcpClient.tools.put(sanitized, new McpTool(sanitized, name, toolDesc, schema));
      log.info("[MCP_DEBUG] tool_registered name={} desc={}", sanitized, toolDesc != null && toolDesc.length() > 100 ? toolDesc.substring(0, 100) : toolDesc);
   }
    Object nextCursor = resultMap.get("nextCursor");
    if (nextCursor instanceof String && !((String) nextCursor).isEmpty()) {
      log.info("xiaozhi_mcp_tools_page sid={} count={} nextCursor={}", ds.sessionId, toolsList.size(), nextCursor);
      sendMcpToolsList(ds, (String) nextCursor);
    } else {
      ds.mcpClient.ready = true;
      log.info("xiaozhi_mcp_ready sid={} tools={}", ds.sessionId, ds.mcpClient.tools.size());
    }
  }

  private DeviceSession findByDeviceId(String deviceId) {
    if (deviceId == null) {
      return null;
    }
    return byDeviceId.get(deviceId);
  }

  public boolean isOnline(String deviceId) {
    DeviceSession ds = findByDeviceId(deviceId);
    return ds != null && ds.session != null && ds.session.isOpen();
  }

  public boolean pushTts(String deviceId, String text) {
    DeviceSession ds = findByDeviceId(deviceId);
    if (ds == null || ds.session == null || !ds.session.isOpen()) {
      return false;
    }
    ds.submit(() -> {
      try {
        final long epoch = ds.replyEpoch;
        sendTtsState(ds, "start", null);
        sendTtsState(ds, "sentence_start", text);
        sendTtsFrames(ds, speechWorkerClient.ttsOpusFrames(text), epoch);
        if (!ds.aborted && ds.replyEpoch == epoch) {
          sendTtsState(ds, "stop", null);
        }
      } catch (Exception ex) {
        log.warn("xiaozhi_push_tts_failed sid={} error={}", ds.sessionId, ex.toString());
      }
    });
    return true;
  }

  private List<ToolSpec> buildReplyTools(DeviceSession ds, Long userId, List<byte[]> turnFrames, String intent) {
    List<ToolSpec> tools = new ArrayList<ToolSpec>();
    if (userId != null) {
      tools.addAll(buildServerTools(userId, ds.device.getDeviceId(), turnFrames));
    }
   List<ToolSpec> mcp = collectTools(ds);
   if (mcp != null) {
     List<ToolSpec> filtered = filterMcpToolsByIntent(mcp, intent);
     tools.addAll(filtered);
     log.info("[TOOL_DEBUG] mcp_total={} mcp_filtered={} intent={}", mcp.size(), filtered.size(), intent);
   }
    List<String> toolNames = new ArrayList<String>();
    for (ToolSpec t : tools) { toolNames.add(t.getName()); }
    log.info("[TOOL_DEBUG] reply_tools total={} names={} intent={}", tools.size(), toolNames, intent);
   return tools;
 }

 private List<ToolSpec> filterMcpToolsByIntent(List<ToolSpec> mcpTools, String intent) {
   if (ChatService.INTENT_TASK.equals(intent)) {
     return mcpTools;
   }
   log.info("[TOOL_DEBUG] skip_mcp_tools chat_intent");
   return new ArrayList<ToolSpec>();
 }

  private List<ToolSpec> buildServerTools(Long userId, String deviceId, List<byte[]> turnFrames) {
    List<ToolSpec> tools = new ArrayList<ToolSpec>();
    String now = ZonedDateTime.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
    tools.add(new ToolSpec("create_reminder",
        "为用户创建定时提醒，到点会在其ESP32设备上语音播报。当前时间(Asia/Shanghai): " + now + "。fire_at请输出ISO8601带+08:00，例如 2026-07-06T08:00:00+08:00。",
        ReminderService.createReminderSchema()));
    tools.add(new ToolSpec("list_reminders", "仅文字列出(不朗读)用户尚未播报的提醒,含已到期待播报的。仅当用户明确要求'列出/有哪些提醒'时使用;若用户要'播放/播报/读提醒'请改用play_due_reminders。", noParamSchema()));
    tools.add(new ToolSpec("cancel_reminder", "取消一条提醒，content为关键词或留空取消最近一条。", ReminderService.cancelReminderSchema()));
    tools.add(new ToolSpec("play_due_reminders", "朗读播报(用语音读出)用户已到点但尚未播报的提醒详情。当用户想听提醒、播报提醒、播放提醒、读提醒、问有什么提醒、或说'你把提醒播报下'等时调用此工具。", noParamSchema()));
    tools.add(new ToolSpec("play_pending_messages", "朗读播报(用语音读出)小程序发来的未读语音留言。当用户说播放消息、播放留言、读消息、读留言、有什么消息、看一下留言、把留言播报下等时调用此工具。", noParamSchema()));
    if (turnFrames != null && !turnFrames.isEmpty()) {
      tools.add(new ToolSpec("send_voice_message_to_app",
          "把当前这段语音作为留言发送给用户的小程序(附转写文字)。当用户说给小程序发消息或留言时调用，content为留言正文。",
          VoiceMessageService.sendVoiceMessageSchema()));
    }
    return tools;
  }

 private String executeReplyTool(DeviceSession ds, String name, String args, Long userId, List<byte[]> turnFrames) throws Exception {
    log.info("[TOOL_DEBUG] dispatch name={} args={}", name, args != null && args.length() > 300 ? args.substring(0, 300) : args);
   if (userId == null) {
     return "设备未绑定，无法执行。";
   }
    String deviceId = ds.device.getDeviceId();
    if ("create_reminder".equals(name)) {
      return reminderService.createFromTool(userId, deviceId, args);
    }
    if ("list_reminders".equals(name)) {
      return reminderService.listAsTool(userId);
    }
    if ("cancel_reminder".equals(name)) {
      return reminderService.cancelAsTool(userId, args);
    }
    if ("play_due_reminders".equals(name)) {
      return playDueRemindersAndSpeak(ds, userId);
    }
    if ("play_pending_messages".equals(name)) {
      return playPendingMessagesAndSpeak(ds, userId);
    }
    if ("send_voice_message_to_app".equals(name)) {
      return voiceMessageService.fromDeviceTurn(userId, deviceId, args, turnFrames);
    }
    return callMcpTool(ds, name, args);
  }

  private String playDueRemindersAndSpeak(DeviceSession ds, Long userId) {
    final long myEpoch = ds.replyEpoch;
    List<ReminderEntity> unplayed = reminderService.findUnplayed(userId);
    if (unplayed.isEmpty()) {
      return "当前没有需要播报的提醒。";
    }
    String text = reminderService.formatRemindersForPlayback(unplayed);
    speakSimple(ds, text);
    if (!ds.aborted && ds.replyEpoch == myEpoch) {
      reminderService.markPlayed(unplayed);
      log.info("xiaozhi_play_reminders_done sid={} count={}", ds.sessionId, unplayed.size());
      return "已通过语音向用户播报了" + unplayed.size() + "条提醒详情，请用一句话简短确认即可，不要重复提醒内容。";
    }
    log.info("xiaozhi_play_reminders_aborted sid={}", ds.sessionId);
    return "提醒播报已中断。";
  }

  private String playPendingMessagesAndSpeak(DeviceSession ds, Long userId) {
    final long myEpoch = ds.replyEpoch;
    List<VoiceMessageEntity> unplayed = voiceMessageService.findUnplayedToDevice(userId);
    if (unplayed.isEmpty()) {
      return "当前没有未读的小程序留言。";
    }
    String text = voiceMessageService.formatMessagesForPlayback(unplayed);
    speakSimple(ds, text);
    if (!ds.aborted && ds.replyEpoch == myEpoch) {
      voiceMessageService.markReadList(unplayed);
      log.info("xiaozhi_play_messages_done sid={} count={}", ds.sessionId, unplayed.size());
      return "已通过语音向用户播报了" + unplayed.size() + "条小程序留言，请用一句话简短确认即可，不要重复留言内容。";
    }
    log.info("xiaozhi_play_messages_aborted sid={}", ds.sessionId);
    return "留言播报已中断。";
  }

  private Map<String, Object> noParamSchema() {
    Map<String, Object> schema = new LinkedHashMap<String, Object>();
    schema.put("type", "object");
    schema.put("properties", new LinkedHashMap<String, Object>());
    return schema;
  }

  private List<ToolSpec> collectTools(DeviceSession ds) {
    if (ds.mcpClient == null || !ds.mcpClient.ready || ds.mcpClient.tools.isEmpty()) {
      return null;
    }
    List<ToolSpec> tools = new ArrayList<ToolSpec>();
    for (McpTool mt : ds.mcpClient.tools.values()) {
      tools.add(new ToolSpec(mt.name, mt.description, mt.inputSchema));
    }
    return tools;
  }

  private String callMcpTool(DeviceSession ds, String toolName, String argumentsJson) throws Exception {
    McpClient mc = ds.mcpClient;
    if (mc == null || !mc.ready) {
      throw new RuntimeException("MCP未就绪");
    }
    McpTool tool = mc.tools.get(toolName);
    if (tool == null) {
      throw new RuntimeException("工具不存在: " + toolName);
    }
    int id = mc.nextId.getAndIncrement();
    CompletableFuture<Map<String, Object>> future = new CompletableFuture<Map<String, Object>>();
    mc.pending.put(id, future);
    try {
      Map<String, Object> args;
      try {
        args = StringUtils.hasText(argumentsJson)
            ? objectMapper.readValue(argumentsJson, new TypeReference<Map<String, Object>>() {})
            : new LinkedHashMap<String, Object>();
      } catch (Exception ex) {
        args = new LinkedHashMap<String, Object>();
      }
      Map<String, Object> payload = new LinkedHashMap<String, Object>();
      payload.put("jsonrpc", "2.0");
      payload.put("id", id);
      payload.put("method", "tools/call");
      Map<String, Object> params = new LinkedHashMap<String, Object>();
      params.put("name", tool.originalName);
      params.put("arguments", args);
     payload.put("params", params);
      log.info("[MCP_DEBUG] call id={} tool={} args={}", id, tool.originalName, argumentsJson);
     sendMcp(ds, payload);
     log.info("xiaozhi_mcp_call sid={} id={} tool={}", ds.sessionId, id, tool.originalName);
      Map<String, Object> result = future.get(15, TimeUnit.SECONDS);
      String text = extractToolResultText(result);
      log.info("xiaozhi_mcp_call_done sid={} id={} result={}", ds.sessionId, id, text);
      return text;
    } catch (Exception ex) {
      log.warn("xiaozhi_mcp_call_failed sid={} id={} tool={} error={}", ds.sessionId, id, tool.originalName, ex.toString());
      throw ex;
    } finally {
      mc.pending.remove(id);
    }
  }

  @SuppressWarnings("unchecked")
  private String extractToolResultText(Object result) {
    if (!(result instanceof Map)) {
      return String.valueOf(result);
    }
    Map<String, Object> map = (Map<String, Object>) result;
    Object content = map.get("content");
    if (content instanceof List && !((List<?>) content).isEmpty()) {
      Object first = ((List<?>) content).get(0);
      if (first instanceof Map) {
        Object text = ((Map<String, Object>) first).get("text");
        if (text != null) {
          return String.valueOf(text);
        }
      }
    }
    return String.valueOf(result);
  }

  private String sanitizeToolName(String name) {
    return name == null ? "" : name.replace(".", "_").replace("-", "_");
  }
  private void startVad(DeviceSession ds) {
    if (!ds.session.isOpen()) {
      return;
    }
    synchronized (ds) {
      cancelVadFuture(ds);
      ds.frames.clear();
      ds.vadReadIndex = 0;
      ds.vadVoiceStarted = false;
      ds.vadVoiceStreak = 0;
      ds.vadNoiseFloor = 0.0;
      long now = System.currentTimeMillis();
      ds.vadLastVoiceTime = now;
      ds.vadListenStart = now;
      long grace = ds.bargeinResume ? bargeinGraceMs : vadGraceMs;
      ds.vadGraceUntil = now + grace;
      ds.bargeinResume = false;
      ds.replying = false;
      ds.vadActive = true;
      ds.vadFuture = vadScheduler.scheduleWithFixedDelay(() -> vadTick(ds), vadPollMs, vadPollMs, TimeUnit.MILLISECONDS);
      log.info("xiaozhi_vad_start sid={} silenceMs={} threshold={} pollMs={}", ds.sessionId, vadSilenceMs, vadThreshold, vadPollMs);
    }
  }

  private void stopVad(DeviceSession ds) {
    synchronized (ds) {
      ds.vadActive = false;
      cancelVadFuture(ds);
    }
  }

  private void cancelVadFuture(DeviceSession ds) {
    if (ds.vadFuture != null) {
      ds.vadFuture.cancel(false);
      ds.vadFuture = null;
    }
  }

  private void vadTick(DeviceSession ds) {
    List<byte[]> newFrames = new ArrayList<byte[]>();
    int totalFrames = 0;
    synchronized (ds) {
      if (!ds.vadActive || ds.replying || ds.speaking || !ds.session.isOpen()) {
        return;
      }
      totalFrames = ds.frames.size();
      if (ds.vadReadIndex < ds.frames.size()) {
        newFrames.addAll(ds.frames.subList(ds.vadReadIndex, ds.frames.size()));
        ds.vadReadIndex = ds.frames.size();
      }
    }
    boolean voice = false;
    double maxRms = 0.0;
    boolean rmsValid = false;
    String vadError = null;
    if (!newFrames.isEmpty()) {
      // 真实 RMS 能量 VAD：解码 Opus 帧并计算 RMS（由 speech-worker 完成）
      List<String> b64Frames = new ArrayList<String>(newFrames.size());
      for (byte[] frame : newFrames) {
        b64Frames.add(Base64.getEncoder().encodeToString(frame));
      }
      Map<String, Object> vadResult = speechWorkerClient.vad(b64Frames, vadThreshold);
      vadError = vadResult.get("error") == null ? null : String.valueOf(vadResult.get("error"));
      Object rmsObj = vadResult.get("maxRms");
      if (rmsObj instanceof Number) {
        maxRms = ((Number) rmsObj).doubleValue();
        rmsValid = (vadError == null);
      }
      if (vadError != null) {
        // speech-worker 不可用时，降级为包大小近似，保证聆听不中断
        int maxFrameSize = 0;
        for (byte[] frame : newFrames) {
          if (frame != null && frame.length > maxFrameSize) {
            maxFrameSize = frame.length;
          }
        }
        voice = maxFrameSize >= vadPacketSizeThreshold;
        maxRms = maxFrameSize * 25.0;
      }
    }
    long now = System.currentTimeMillis();
    boolean closeForStandby = false;
    boolean standbyKeepAlive = false;
    synchronized (ds) {
      if (!ds.vadActive || ds.replying || ds.speaking || !ds.session.isOpen()) {
        return;
      }
      if (now < ds.vadGraceUntil) {
        return;
      }
      // 自适应噪声地板：有效阈值 = max(固定阈值, 噪声地板 × 倍数)，随背景噪声升降
      double effectiveThreshold = Math.max(vadThreshold, ds.vadNoiseFloor * vadNoiseMultiplier);
      if (!newFrames.isEmpty() && rmsValid) {
        voice = maxRms >= effectiveThreshold;
        if (!voice && maxRms > 0) {
          // 静默帧：用指数移动平均更新噪声地板（说话帧不参与，避免污染）
          ds.vadNoiseFloor = ds.vadNoiseFloor == 0.0
              ? maxRms
              : ds.vadNoiseFloor * (1.0 - VAD_NOISE_ALPHA) + maxRms * VAD_NOISE_ALPHA;
        }
      }
      log.info("xiaozhi_vad_tick sid={} newFrames={} voice={} maxRms={} noiseFloor={} effThr={} total={} error={}",
          ds.sessionId, newFrames.size(), voice, maxRms, ds.vadNoiseFloor, effectiveThreshold, totalFrames, vadError);
      if (voice) {
        ds.vadVoiceStreak++;
        if (!ds.vadVoiceStarted && ds.vadVoiceStreak >= voiceConfirmTicks) {
          log.info("xiaozhi_vad_voice_start sid={} maxRms={} streak={}", ds.sessionId, maxRms, ds.vadVoiceStreak);
          ds.vadVoiceStarted = true;
        }
        if (ds.vadVoiceStarted) {
          ds.vadLastVoiceTime = now;
        }
      } else {
        ds.vadVoiceStreak = 0;
        if (ds.vadVoiceStarted && now - ds.vadLastVoiceTime >= vadSilenceMs) {
          log.info("xiaozhi_vad_end_of_speech sid={} silenceMs={}", ds.sessionId, now - ds.vadLastVoiceTime);
          triggerReply(ds);
          return;
        }
      }
      // 已移除固定最大聆听时长（vadMaxListenMs）强制截断：端点完全由静默窗口驱动，
      // 只要仍在说话就持续聆听，静默 1 秒后才回答。
      if (!ds.vadVoiceStarted) {
        long listenElapsed = now - ds.vadListenStart;
        if (listenElapsed >= vadIdleTimeoutMs) {
          ds.vadActive = false;
          cancelVadFuture(ds);
          sendStt(ds, "");
          if (idleCloseConnection) {
            log.info("xiaozhi_vad_idle_timeout sid={} elapsed={} idleMs={} -> closing session to standby", ds.sessionId, listenElapsed, vadIdleTimeoutMs);
            closeForStandby = true;
          } else {
            // 通道保活：只让设备回 idle 等唤醒词，WS 不断开，省下一轮 TCP+WS+hello 重建
            log.info("xiaozhi_vad_idle_standby sid={} elapsed={} idleMs={} -> keepalive standby", ds.sessionId, listenElapsed, vadIdleTimeoutMs);
            standbyKeepAlive = true;
          }
        }
      }
    }
   if (closeForStandby) {
      closeSession(ds);
    } else if (standbyKeepAlive) {
      sendListenStop(ds);
    }
  }

  private void sendListenStop(DeviceSession ds) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("type", "listen");
    root.put("session_id", ds.sessionId);
    root.put("state", "stop");
    sendJson(ds, root);
  }

  private void closeSession(DeviceSession ds) {
    try {
      if (ds.session != null && ds.session.isOpen()) {
        ds.session.close(CloseStatus.NORMAL);
        log.info("xiaozhi_session_closed_to_standby sid={}", ds.sessionId);
      }
    } catch (Exception ex) {
      log.warn("xiaozhi_close_session_failed sid={} error={}", ds.sessionId, ex.toString());
    }
  }

  private void triggerReply(DeviceSession ds) {
    ds.vadActive = false;
    ds.replying = true;
    ds.tListenEnd = System.currentTimeMillis();
    ds.tAsrDone = 0L;
    ds.tLlmFirstDelta = 0L;
    ds.tTtsFirstFrame = 0L;
    final List<byte[]> snapshot = new ArrayList<byte[]>(ds.frames);
    ds.frames.clear();
    ds.vadReadIndex = 0;
    cancelVadFuture(ds);
    ds.submit(() -> safeSpeak(ds, "reply", () -> speakReply(ds, snapshot)));
  }

  private void safeSpeak(DeviceSession ds, String tag, Runnable task) {
    try {
      task.run();
    } catch (Exception ex) {
      log.error("xiaozhi_speak_failed sid={} tag={} error={}", ds.sessionId, tag, ex.toString(), ex);
      try {
        sendTtsState(ds, "stop", null);
      } catch (Exception ignore) {
      }
    }
  }

  private void handleReminderPrompt(DeviceSession ds) {
    Long userId = deviceBindingService.findActiveBinding(ds.device).map(DeviceBindingEntity::getUserId).orElse(null);
    if (userId == null) {
      closeSession(ds);
      return;
    }
    List<ReminderEntity> newlyReminders = reminderService.findNewlyDueAndNotify(userId);
    List<VoiceMessageEntity> newlyMessages = voiceMessageService.findNewlyArrivedAndNotify(userId);
    if (newlyReminders.isEmpty() && newlyMessages.isEmpty()) {
      closeSession(ds);
    } else {
      StringBuilder sb = new StringBuilder();
      if (!newlyReminders.isEmpty()) {
        sb.append("你有").append(newlyReminders.size()).append("条提醒需要播报吗？");
      }
      if (!newlyMessages.isEmpty()) {
        sb.append("你有").append(newlyMessages.size()).append("条新留言，需要播放吗？");
      }
      speakSimple(ds, sb.toString());
    }
  }

  private void handleWake(DeviceSession ds) {
    Long userId = deviceBindingService.findActiveBinding(ds.device).map(DeviceBindingEntity::getUserId).orElse(null);
    if (userId == null) {
      speakGreeting(ds);
      return;
    }
    List<ReminderEntity> unplayed = reminderService.findUnplayed(userId);
    if (!unplayed.isEmpty()) {
      speakWakeWithReminders(ds, unplayed);
      return;
    }
    voiceMessageService.findNewlyArrivedAndNotify(userId);
    List<VoiceMessageEntity> unreadMessages = voiceMessageService.findUnplayedToDevice(userId);
    if (!unreadMessages.isEmpty()) {
      speakSimple(ds, "你有" + unreadMessages.size() + "条新留言，需要播放吗？");
    } else {
      speakGreeting(ds);
    }
  }

  private void speakSimple(DeviceSession ds, String text) {
    final long myEpoch = ds.replyEpoch;
    if (ds.aborted) {
      return;
    }
    log.info("xiaozhi_speak_simple sid={} text={}", ds.sessionId, text);
    sendTtsState(ds, "start", null);
    sendTtsState(ds, "sentence_start", text);
    int sent = sendTtsFramesStream(ds, text, myEpoch);
    log.info("xiaozhi_speak_simple_done sid={} frames={}", ds.sessionId, sent);
    if (!ds.aborted && ds.replyEpoch == myEpoch) {
      sendTtsState(ds, "stop", null);
    }
  }

  private void speakWakeWithReminders(DeviceSession ds, List<ReminderEntity> reminders) {
    final long myEpoch = ds.replyEpoch;
    if (ds.aborted) {
      return;
    }
    StringBuilder sb = new StringBuilder();
    sb.append(reminderService.formatRemindersForPlayback(reminders));
    if (StringUtils.hasText(wakeGreeting)) {
      sb.append(wakeGreeting);
    }
    String text = sb.toString();
    log.info("xiaozhi_wake_reminders sid={} count={} textLen={}", ds.sessionId, reminders.size(), text.length());
    sendTtsState(ds, "start", null);
    sendTtsState(ds, "sentence_start", text);
    int sent = sendTtsFrames(ds, speechWorkerClient.ttsOpusFrames(text), myEpoch);
    log.info("xiaozhi_wake_reminders_done sid={} frames={}", ds.sessionId, sent);
    if (!ds.aborted && ds.replyEpoch == myEpoch) {
      sendTtsState(ds, "stop", null);
      reminderService.markPlayed(reminders);
      log.info("xiaozhi_wake_reminders_marked_played sid={} count={}", ds.sessionId, reminders.size());
    } else {
      log.info("xiaozhi_wake_reminders_skip_mark sid={} aborted={} epochMatch={}", ds.sessionId, ds.aborted, ds.replyEpoch == myEpoch);
    }
  }

  private void speakGreeting(DeviceSession ds) {
    final long myEpoch = ds.replyEpoch;
    if (ds.aborted) {
      return;
    }
    log.info("xiaozhi_greeting_start sid={} text={}", ds.sessionId, wakeGreeting);
    sendTtsState(ds, "start", null);
    sendTtsState(ds, "sentence_start", wakeGreeting);
    int sent = sendTtsFrames(ds, speechWorkerClient.ttsOpusFrames(wakeGreeting), myEpoch);
    log.info("xiaozhi_greeting_done sid={} frames={}", ds.sessionId, sent);
    if (!ds.aborted && ds.replyEpoch == myEpoch) {
      sendTtsState(ds, "stop", null);
    }
  }

  private void speakReply(DeviceSession ds, List<byte[]> frames) {
    final long myEpoch = ds.replyEpoch;
    boolean standby = false;
    try {
      List<String> encodedFrames = new ArrayList<String>();
      for (byte[] frame : frames) {
        encodedFrames.add(Base64.getEncoder().encodeToString(frame));
      }
      Map<String, Object> asr = speechWorkerClient.asrOpusFrames(encodedFrames);
      ds.tAsrDone = System.currentTimeMillis();
      String text = stringValue(asr.get("text"));
      log.info("xiaozhi_asr sid={} frames={} provider={} text=[{}]", ds.sessionId, encodedFrames.size(), asr.get("provider"), text);
      sendStt(ds, text);
      if (!StringUtils.hasText(text) || ds.aborted) {
        if (!ds.aborted && ds.replyEpoch == myEpoch) {
          sendTtsState(ds, "stop", null);
          standby = true;
        }
        return;
      }
      sendTtsState(ds, "start", null);
      streamSpeakReply(ds, text, frames);
    } finally {
      try {
        if (standby) {
          log.info("xiaozhi_empty_reply_standby sid={}", ds.sessionId);
          closeSession(ds);
        } else if (ds.session.isOpen() && !ds.aborted && ds.replyEpoch == myEpoch) {
          startVad(ds);
        } else if (ds.session.isOpen() && ds.replyEpoch != myEpoch) {
          log.info("xiaozhi_speak_reply_stale sid={} myEpoch={} curEpoch={} aborted={}", ds.sessionId, myEpoch, ds.replyEpoch, ds.aborted);
        }
      } catch (Exception ex) {
        log.warn("xiaozhi_vad_restart_failed sid={} error={}", ds.sessionId, ex.toString());
      }
    }
  }

  private void streamSpeakReply(DeviceSession ds, String text, List<byte[]> turnFrames) {
    final long myEpoch = ds.replyEpoch;
    Long userId = deviceBindingService.findActiveBinding(ds.device).map(DeviceBindingEntity::getUserId).orElse(null);
    if (userId == null) {
      String reply = "请先在小程序输入设备验证码完成绑定。";
      sendTtsState(ds, "start", null);
      sendTtsState(ds, "sentence_start", reply);
      sendTtsFrames(ds, speechWorkerClient.ttsOpusFrames(reply), myEpoch);
      if (!ds.aborted && ds.replyEpoch == myEpoch) {
        sendTtsState(ds, "stop", null);
      }
      return;
    }
    if (ds.chatSessionId == null) {
      ChatSessionResponse session = chatService.findOrCreateDeviceSession(userId, ds.device.getDeviceId());
      ds.chatSessionId = session.getId();
    }
    final SentenceSplitter splitter = new SentenceSplitter();
    final AtomicBoolean firstSent = new AtomicBoolean(ds.speaking);
   final AtomicBoolean anySent = new AtomicBoolean(false);
   final java.util.function.BooleanSupplier cancelled = () -> ds.aborted || ds.replyEpoch != myEpoch;
   String intent = chatService.classifyIntent(text);
   List<ToolSpec> tools = buildReplyTools(ds, userId, turnFrames, intent);
   ToolExecutor executor = (tools == null || tools.isEmpty())
       ? null
       : (name, args) -> executeReplyTool(ds, name, args, userId, turnFrames);
   log.info("xiaozhi_stream_chat_start sid={} tools={} epoch={}", ds.sessionId, tools == null ? 0 : tools.size(), myEpoch);
    String systemHint = null;
    StringBuilder hintBuilder = new StringBuilder();
    List<ReminderEntity> unplayedReminders = reminderService.findUnplayed(userId);
    if (!unplayedReminders.isEmpty()) {
      hintBuilder.append("[设备上下文] 当前用户有").append(unplayedReminders.size()).append("条已到点的提醒尚未播报。意图判断：只要用户本回合想听、播报、播放、读或看一下提醒（例如播报提醒、读一下提醒、有什么提醒、说一下提醒、提醒是什么、你把提醒播报下等），就必须调用 play_due_reminders 工具朗读播报提醒详情，禁止自己概括或回答没有提醒；只有用户明确表示不用播报或在聊完全无关的话题时才不调用。");
    }
    List<VoiceMessageEntity> unplayedMessages = voiceMessageService.findUnplayedToDevice(userId);
    if (!unplayedMessages.isEmpty()) {
      hintBuilder.append("[设备上下文] 当前用户有").append(unplayedMessages.size()).append("条未读的小程序语音留言。意图判断：只要用户本回合想听、播报、播放、读或看一下消息或留言（例如播放消息、读留言、有什么消息、看一下留言、把留言播报下等），就必须调用 play_pending_messages 工具朗读播报留言内容，禁止自己概括或回答没有留言；只有用户明确表示不用播报或在聊完全无关的话题时才不调用。");
    }
    if (hintBuilder.length() > 0) {
      systemHint = hintBuilder.toString();
    }
    String fullReply = chatService.streamSendMessageWithTools(userId, ds.chatSessionId, text, tools, executor, delta -> {
      if (cancelled.getAsBoolean() || delta == null || delta.isEmpty()) {
        return;
      }
      if (ds.tLlmFirstDelta == 0L) {
        ds.tLlmFirstDelta = System.currentTimeMillis();
      }
      for (String sentence : splitter.feed(delta)) {
        if (cancelled.getAsBoolean()) {
          return;
        }
        speakOneSentence(ds, sentence, firstSent, myEpoch);
        anySent.set(true);
      }
   }, cancelled, systemHint, intent);
    if (!cancelled.getAsBoolean()) {
      String tail = splitter.flush();
      if (tail != null && !tail.isEmpty()) {
        speakOneSentence(ds, tail, firstSent, myEpoch);
        anySent.set(true);
      }
    }
    if (!cancelled.getAsBoolean() && !anySent.get() && StringUtils.hasText(fullReply)) {
      sendTtsState(ds, "start", null);
      sendTtsState(ds, "sentence_start", fullReply);
      sendTtsFrames(ds, speechWorkerClient.ttsOpusFrames(fullReply), myEpoch);
    }
    if (!cancelled.getAsBoolean()) {
      sendTtsState(ds, "stop", null);
    }
    if (ds.tListenEnd > 0L) {
      log.info("LATENCY sid={} endpoint_asr={} llm_first={} tts_first={} total={}",
          ds.sessionId,
          ds.tAsrDone > 0L ? ds.tAsrDone - ds.tListenEnd : -1,
          ds.tLlmFirstDelta > 0L && ds.tAsrDone > 0L ? ds.tLlmFirstDelta - ds.tAsrDone : -1,
          ds.tTtsFirstFrame > 0L && ds.tLlmFirstDelta > 0L ? ds.tTtsFirstFrame - ds.tLlmFirstDelta : -1,
          ds.tTtsFirstFrame > 0L ? ds.tTtsFirstFrame - ds.tListenEnd : -1);
    }
    log.info("xiaozhi_stream_chat_done sid={} aborted={} epochMatch={} anySent={}", ds.sessionId, ds.aborted, ds.replyEpoch == myEpoch, anySent.get());
  }

  private void speakOneSentence(DeviceSession ds, String sentence, AtomicBoolean firstSent, long myEpoch) {
    if (ds.aborted || ds.replyEpoch != myEpoch || sentence == null || sentence.isEmpty()) {
      return;
    }
    sentence = LlmGateway.stripEmoji(sentence);
    if (sentence.isEmpty()) {
      return;
    }
    if (firstSent.compareAndSet(false, true)) {
      sendTtsState(ds, "start", null);
    }
    sendTtsState(ds, "sentence_start", sentence);
    int sent = sendTtsFramesStream(ds, sentence, myEpoch);
    log.info("xiaozhi_stream_sentence sid={} frames={}", ds.sessionId, sent);
  }

  private static final String SENTENCE_DELIMS = "。！？；…\n\r.!?;";

  private static class SentenceSplitter {
    private final StringBuilder buf = new StringBuilder();

    List<String> feed(String delta) {
      List<String> out = new ArrayList<String>();
      if (delta == null || delta.isEmpty()) {
        return out;
      }
      buf.append(delta);
      int idx;
      while ((idx = nextDelim()) >= 0) {
        int cut = idx + 1;
        String sentence = buf.substring(0, cut).trim();
        buf.delete(0, cut);
        if (!sentence.isEmpty()) {
          out.add(sentence);
        }
      }
      return out;
    }

    String flush() {
      if (buf.length() == 0) {
        return null;
      }
      String s = buf.toString().trim();
      buf.setLength(0);
      return s.isEmpty() ? null : s;
    }

    private int nextDelim() {
      for (int i = 0; i < buf.length(); i++) {
        if (SENTENCE_DELIMS.indexOf(buf.charAt(i)) >= 0) {
          return i;
        }
      }
      return -1;
    }
  }

  private void speakBindingPrompt(DeviceSession ds) {
    final long myEpoch = ds.replyEpoch;
    String reply = "请先在小程序设备页输入验证码完成绑定。";
    sendStt(ds, reply);
    sendTtsState(ds, "start", null);
    sendTtsState(ds, "sentence_start", reply);
    sendTtsFrames(ds, speechWorkerClient.ttsOpusFrames(reply), myEpoch);
    if (!ds.aborted && ds.replyEpoch == myEpoch) {
      sendTtsState(ds, "stop", null);
    }
  }

  private int sendTtsFramesStream(DeviceSession ds, String text, long myEpoch) {
    final int[] sent = {0};
    // 时间轴定速：保持设备端约 ttsLeadMs 缓冲，产帧慢则不空等、产帧快则限流防设备缓冲溢出
    final long streamStart = System.currentTimeMillis();
    final long[] sentAudioMs = {0L};
    try {
      speechWorkerClient.ttsOpusFramesStream(text, frameBytes -> {
        if (ds.aborted || ds.replyEpoch != myEpoch) {
          throw new RuntimeException("aborted");
        }
        try {
          ds.session.sendMessage(new BinaryMessage(frameBytes));
          sent[0]++;
          if (ds.tTtsFirstFrame == 0L) {
            ds.tTtsFirstFrame = System.currentTimeMillis();
          }
          sentAudioMs[0] += FRAME_INTERVAL_MS;
          long ahead = sentAudioMs[0] - (System.currentTimeMillis() - streamStart);
          if (ahead > ttsLeadMs) {
            Thread.sleep(Math.min(ahead - ttsLeadMs, FRAME_INTERVAL_MS));
          }
        } catch (InterruptedException ie) {
          Thread.currentThread().interrupt();
          throw new RuntimeException("interrupted");
        } catch (Exception ex) {
          throw new RuntimeException(ex);
        }
      });
    } catch (Exception ex) {
      if (sent[0] == 0) {
        log.warn("xiaozhi_tts_stream_fallback sid={} error={}", ds.sessionId, ex.toString());
        return sendTtsFrames(ds, speechWorkerClient.ttsOpusFrames(text), myEpoch);
      }
      log.info("xiaozhi_tts_stream_stopped sid={} sent={} error={}", ds.sessionId, sent[0], ex.toString());
    }
    return sent[0];
  }

  private int sendTtsFrames(DeviceSession ds, Map<String, Object> tts, long myEpoch) {
    Object frames = tts.get("frames");
    if (!(frames instanceof List)) {
      log.warn("xiaozhi_tts_no_frames sid={} provider={} message={}", ds.sessionId, tts.get("provider"), tts.get("message"));
      return 0;
    }
    int sent = 0;
    long streamStart = System.currentTimeMillis();
    long sentAudioMs = 0L;
    for (Object frame : (List<?>) frames) {
      if (ds.aborted || ds.replyEpoch != myEpoch) {
        break;
      }
      try {
        byte[] bytes = Base64.getDecoder().decode(String.valueOf(frame));
        ds.session.sendMessage(new BinaryMessage(bytes));
        sent++;
        if (ds.tTtsFirstFrame == 0L) {
          ds.tTtsFirstFrame = System.currentTimeMillis();
        }
        sentAudioMs += FRAME_INTERVAL_MS;
        long ahead = sentAudioMs - (System.currentTimeMillis() - streamStart);
        if (ahead > ttsLeadMs) {
          Thread.sleep(Math.min(ahead - ttsLeadMs, FRAME_INTERVAL_MS));
        }
      } catch (InterruptedException ie) {
        Thread.currentThread().interrupt();
        break;
      } catch (Exception ex) {
        log.warn("xiaozhi_tts_frame_send_failed sid={} error={}", ds.sessionId, ex.toString());
        break;
      }
    }
    return sent;
  }

  private String chat(DeviceSession ds, String text) {
    Long userId = deviceBindingService.findActiveBinding(ds.device).map(DeviceBindingEntity::getUserId).orElse(null);
    if (userId == null) {
      return "请先在小程序输入设备验证码完成绑定。";
    }
    if (ds.chatSessionId == null) {
      ChatSessionResponse session = chatService.findOrCreateDeviceSession(userId, ds.device.getDeviceId());
      ds.chatSessionId = session.getId();
    }
    List<ToolSpec> tools = collectTools(ds);
    if (tools != null && !tools.isEmpty()) {
      log.info("xiaozhi_mcp_chat sid={} tools={}", ds.sessionId, tools.size());
      ChatMessageResponse response = chatService.sendMessageWithTools(userId, ds.chatSessionId, text, tools,
          (name, args) -> callMcpTool(ds, name, args));
      return response.getContent();
    }
    ChatMessageResponse response = chatService.sendMessage(userId, ds.chatSessionId, new SendMessageRequest(text, "DEVICE"));
    return response.getContent();
  }

  private Map<String, Object> hello(DeviceSession ds) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("type", "hello");
    root.put("transport", "websocket");
    root.put("session_id", ds.sessionId);
    Map<String, Object> audio = new LinkedHashMap<String, Object>();
    audio.put("format", "opus");
    audio.put("sample_rate", 16000);
    audio.put("channels", 1);
    audio.put("frame_duration", 60);
    root.put("audio_params", audio);
    return root;
  }

  private Map<String, Object> ack(String sessionId) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("type", "ack");
    root.put("session_id", sessionId);
    return root;
  }

  private void sendStt(DeviceSession ds, String text) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("type", "stt");
    root.put("session_id", ds.sessionId);
    root.put("text", text == null ? "" : text);
    sendJson(ds, root);
  }

  private void sendTtsState(DeviceSession ds, String state, String text) {
    if ("start".equals(state)) {
      ds.speaking = true;
    } else if ("stop".equals(state)) {
      ds.speaking = false;
    }
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("type", "tts");
    root.put("session_id", ds.sessionId);
    root.put("state", state);
    if (text != null) {
      root.put("text", text);
    }
    sendJson(ds, root);
  }

  private void sendJson(DeviceSession ds, Map<String, Object> data) {
    try {
      ds.session.sendMessage(new TextMessage(objectMapper.writeValueAsString(data)));
    } catch (Exception ex) {
      log.warn("xiaozhi_ws_send_failed sid={} error={}", ds.sessionId, ex.toString());
    }
  }

  private String header(WebSocketSession session, String name) {
    List<String> values = session.getHandshakeHeaders().get(name);
    return values == null || values.isEmpty() ? null : values.get(0);
  }

  private String stringValue(Object value) {
    return value == null ? null : String.valueOf(value);
  }

  private static class McpClient {
    final Map<String, McpTool> tools = new ConcurrentHashMap<String, McpTool>();
    final Map<Integer, CompletableFuture<Map<String, Object>>> pending = new ConcurrentHashMap<Integer, CompletableFuture<Map<String, Object>>>();
    final AtomicInteger nextId = new AtomicInteger(100);
    volatile boolean ready = false;
  }

  private static class McpTool {
    final String name;
    final String originalName;
    final String description;
    final Map<String, Object> inputSchema;
    McpTool(String name, String originalName, String description, Map<String, Object> inputSchema) {
      this.name = name;
      this.originalName = originalName;
      this.description = description;
      this.inputSchema = inputSchema;
    }
  }
  private static class DeviceSession {
    private final DeviceEntity device;
    private final String clientId;
    private final boolean bound;
    private final String sessionId = UUID.randomUUID().toString();
    private final List<byte[]> frames = new ArrayList<byte[]>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
      Thread t = new Thread(r, "xiaozhi-ws-" + sessionId);
      t.setDaemon(true);
      return t;
    });
    private volatile boolean aborted;
    private volatile boolean speaking = false;
    private boolean bargeinResume = false;
    private int vadVoiceStreak = 0;
    private double vadNoiseFloor = 0.0;
    private volatile long replyEpoch = 0;
    private Long chatSessionId;
    private WebSocketSession session;
    private boolean vadActive = false;
    private boolean replying = false;
    private boolean vadVoiceStarted = false;
    private long vadLastVoiceTime = 0L;
    private long vadListenStart = 0L;
    private long vadGraceUntil = 0L;
    private int vadReadIndex = 0;
    private ScheduledFuture<?> vadFuture = null;
    private ScheduledFuture<?> heartbeatFuture = null;
    private volatile long tListenEnd = 0L;
    private volatile long tAsrDone = 0L;
    private volatile long tLlmFirstDelta = 0L;
    private volatile long tTtsFirstFrame = 0L;
    private McpClient mcpClient;
    private String authToken;

    private DeviceSession(DeviceEntity device, String clientId, boolean bound) {
      this.device = device;
      this.clientId = clientId;
      this.bound = bound;
    }

    void submit(Runnable task) {
      worker.submit(task);
    }

    void shutdown() {
      worker.shutdownNow();
    }
  }
}
