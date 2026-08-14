# 语音定时提醒 + 设备/小程序双向语音消息 方案

> 版本：v2（调整：双向语音消息改为“状态感知 + 显式播放”模型）  
> 范围：ESP32 设备 + 微信小程序，均通过语音设置定时提醒；到点设备播报；设备与小程序互发语音（含 ASR 转写文字）。  
> 目标：在现有 `backend`(Spring Boot) + `speech-worker`(Python) + `frontend-uniapp` + `esp32-main` 架构上最小侵入落地。

---

## 1. 现状盘点（可直接复用的能力）

| 能力 | 位置 | 说明 |
|---|---|---|
| 设备 WebSocket | `XiaozhiWebSocketHandler` (`/xiaozhi/v1/`) | 设备鉴权连接、JSON+opus 双向、`tts/stt/listen/abort/mcp` |
| 下行 TTS 推送 | `sendTtsState` + `sendTtsFrames` | 服务端主动发 `tts start/sentence_start/stop` + opus 帧，设备 `OnIncomingAudio` 播放 |
| 上行音频 + ASR | `triggerReply`→`speakReply`→`asrOpusFrames` | 设备 opus 帧快照→whisper 转写 |
| LLM 工具调用 | `ChatService.streamSendMessageWithTools` / `sendMessageWithTools`；`LlmGateway.chatWithToolLoop/streamChat`；`ToolSpec/ToolExecutor` | 设备(`streamSpeakReply` 已用 `collectTools`)与小程序聊天链路均支持 function call |
| 设备 MCP 工具 | `collectTools`/`callMcpTool`/`McpClient` | 固件侧注册的工具；本方案提醒/消息工具走**服务端**工具，需与 MCP 工具合并 |
| 小程序 ASR/TTS | `SpeechController` `/api/v1/speech/asr`(上传 mp3)、`/tts`、`/files/{name}` | 小程序 `voice.vue` 已用 `getRecorderManager` 录 mp3 上传 |
| opus 编解码 | `speech-worker/opus_codec.py`：`decode_opus_frames_to_wav_with_energy`、`ttsOpusFrames`、`audio_file_to_opus_frames`(任意音频→opus) | 双向语音转码基础 |
| 设备↔用户绑定 | `DeviceBindingService.findActiveBinding(device)`→`userId`；`validateToken` | 提醒/消息按用户→设备寻址 |
| Spring 异步 | `EmotionBackendApplication` 已 `@EnableAsync` | 但**缺 `@EnableScheduling`**，需补 |

**关键缺口（本方案要新建）**：提醒持久化与调度、设备按 deviceId 推送索引、服务端 LLM 工具、语音消息存储与转码、消息待读状态机、`@EnableScheduling`。

---

## 2. 总体架构

```
┌─────────────┐   REST(opid)   ┌──────────────────────────────┐   WS(/xiaozhi/v1)   ┌──────────────┐
│  小程序      │ ─────────────▶ │         backend              │ ◀─────────────────▶ │  ESP32 设备   │
│ (uniapp)    │ ◀───────────── │  (Spring Boot)               │   JSON + opus 帧     │ (xiaozhi协议)│
└─────────────┘   /api/v1/...   └──────────────────────────────┘                      └──────────────┘
       │                            │   ▲                                                      │
       │ 录音mp3上传                │   │ @Scheduled 扫描到期提醒                               │ SendAudio(opus)
       │                            ▼   │                                                      │
       │                      ┌──────────────┐         ┌────────────────┐                    │
       │                      │ ReminderSvc  │         │ speech-worker  │ ◀── asr/tts/转opus─┘
       │                      │ VoiceMsgSvc  │         │  (Python)      │
       │                      │ (JPA+调度)   │         └────────────────┘
       │                      └──────┬───────┘
       │                             │ LLM 工具: create_reminder / play_pending_messages / send_voice_message_to_app
       │                             ▼
       │                      ┌──────────────┐
       └──拉取/订阅通知────── │   MySQL/H2   │
                              └──────────────┘
```

- **提醒**：两端语音→LLM 抽取时间/内容→`reminder` 表→`@Scheduled` 扫描→设备在线则推 TTS 播报，离线则落库+小程序订阅通知。
- **语音消息（不自动播报）**：消息到达只入“待读”队列并提示；设备唤醒或新消息时给提示→进入聆听；用户说“播放消息”才播报；否则永远待读。

---

## 3. 数据模型

### 3.1 `reminder` 表

| 字段 | 类型 | 说明 |
|---|---|---|
| id | bigint PK | |
| user_id | bigint | 归属用户 |
| device_id | varchar(128) | 目标设备 |
| content | varchar(500) | 提醒内容 |
| fire_at | datetime | 首次/下次触发时间(Asia/Shanghai) |
| repeat_rule | varchar(16) | NONE / DAILY / WEEKLY / WEEKDAYS |
| repeat_until | datetime null | 重复截止；null=长期 |
| status | varchar(16) | PENDING / FIRED / DONE / CANCELLED |
| source | varchar(16) | DEVICE / APP |
| last_fired_at | datetime null | |
| created_at / updated_at | datetime | |

实体 `ReminderEntity` + `ReminderRepository`，放 `backend/.../reminder/` 包。

### 3.2 `voice_message` 表

| 字段 | 类型 | 说明 |
|---|---|---|
| id | bigint PK | |
| user_id | bigint | |
| device_id | varchar(128) | |
| direction | varchar(16) | DEVICE_TO_APP / APP_TO_DEVICE |
| audio_file | varchar(128) | speech-worker OUTPUT_DIR 文件名 |
| audio_format | varchar(16) | opus / mp3 |
| asr_text | varchar(1000) | ASR 转写文字 |
| duration_ms | int | |
| status | varchar(16) | UNREAD(待读) / READ(已读) |
| created_at / read_at | datetime | |

> - 设备→小程序存 opus（设备原生）；小程序播放时 worker 转 mp3。  
> - 小程序→设备存 mp3（小程序原生）；下发设备时 worker 转 opus 帧。  
> - `voice_message` 同时写一条 `chat_message`（source=DEVICE/APP），用 metadata 关联 voice_message_id，便于统一历史页。

**待读计数语义（对称）**：
- 设备“待读 N 条” = `direction=APP_TO_DEVICE AND status=UNREAD` 计数（小程序发来、设备未播报）。
- 小程序“待读 N 条” = `direction=DEVICE_TO_APP AND status=UNREAD` 计数（设备发来、小程序未打开）。

---

## 4. 语音定时提醒（到点自动播报，与消息模型独立）

> 提醒是**时间驱动**：到点即播报（用户显式设过时间，视为强提醒）。语音消息是**事件驱动 + 显式播放**（见 §5）。两者独立，互不影响状态机。

### 4.1 两端语音设置流程（统一）

```
语音输入 → ASR 文本 → LLM(带 create_reminder 工具) → 工具调用 → ReminderService.create → 入库 PENDING
                                                                          → 调度器登记
                                                                          → 设备/小程序语音确认“已设好提醒”
```

- **设备端**：复用 `streamSpeakReply`；`collectTools` 合并服务端工具，`ToolExecutor` 路由。
- **小程序端**：`ChatController.sendMessage`→`ChatService`，注入提醒工具集，复用 `sendMessageWithTools`。

### 4.2 LLM 工具

```json
{
  "name": "create_reminder",
  "description": "为用户创建定时提醒，到点在其 ESP32 设备上语音播报。可处理相对/绝对时间。",
  "parameters": {
    "type": "object",
    "properties": {
      "fire_at": {"type": "string", "description": "ISO8601 或自然语言，如 2026-07-06T08:00:00+08:00 / 明天上午8点"},
      "content": {"type": "string"},
      "repeat": {"type": "string", "enum": ["NONE","DAILY","WEEKLY","WEEKDAYS"], "default": "NONE"}
    },
    "required": ["fire_at", "content"]
  }
}
```

另附 `list_reminders`、`cancel_reminder`。时间归一化：优先 LLM 输出 ISO，服务端按 `Asia/Shanghai` 校验/兜底解析；早于当前时间视为过期，回执让用户重设。

### 4.3 调度与到点播报

- `@EnableScheduling`（加到 `EmotionBackendApplication`）。
- `ReminderScheduler`：`@Scheduled(fixedDelayString="${reminder.scan-ms:15000}")` 扫 `status=PENDING AND fire_at<=now`。
- 命中→`fireReminder`：
  1. 查设备在线会话（§7 索引）。
  2. 在线：`handleAbort` 语义打断当前对话（`replyEpoch++`）→ `sendTtsState(start)` → `sendTtsFrames(ttsOpusFrames("提醒：{content}"))` → `sendTtsState(stop)` → 标记 FIRED/DONE；repeat 则算下次。
  3. 离线：留 PENDING，写小程序订阅通知；设备重连补播（`reminder.catchup-max:3`）。
- 启动恢复：过期且超 `reminder.missed-ttl-min` 的丢弃并通知；其余补播。

### 4.4 提醒管理接口（小程序）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/v1/reminders` | 列表 |
| POST | `/api/v1/reminders/{id}/cancel` | 取消 |
| POST | `/api/v1/reminders/{id}/done` | 完成 |
| DELETE | `/api/v1/reminders/{id}` | 删除 |

---

## 5. 设备 ↔ 小程序 双向语音消息（状态感知 + 显式播放）

### 5.1 状态模型总则

- **消息永不自动播报**。新消息只入“待读(UNREAD)”，等用户显式触发播放/打开。
- 每侧只统计“发给自己且未读”的数量作为待读徽标。
- 设备侧播放由语音指令“播放消息”触发；小程序侧由点击进入并播放/查看触发。

### 5.2 设备状态机

```
            新消息到达(WS在线)            唤醒词
  ┌──────────────────────────┐    ┌──────────────────────────┐
  │                          ▼    │                          ▼
[ 待机/Idle ]  ──提示+聆听──▶  [ 聆听 Listening ]  ──说“播放消息”──▶ [ 播报 Speaking ]
  ▲   待读N徽标                  │                                  │ 播完待读消息→置READ
  │   (WS常连,显示时钟+N)        │ 说别的→正常对话                    │
  │                              │ 静音超时→回待机(N保留)            │
  └──────────────────────────────┴──────────────────────────────────┘
```

**设备行为（4 条规则）**：

1. **待机(Idle)显示**：常电场景下设备保持 WS 常连（不因无语音超时断开，见 §9），屏显时钟 + “待读 N 条留言”徽标（N>0 才显示）。N 缓存到 NVS，断电/断网后仍可显示上次值。
2. **新消息到达（设备在线且 Idle）**：服务端推 `notification{kind:voice_message, unread:N}` → 设备短提示音 + 播一句提示 TTS（“收到一条新消息，说‘播放消息’即可收听”）→ 提示 TTS 结束后**自动进入聆听**（auto-stop 模式，固件现有行为）。
   - 若设备正在对话/播报中：不打断，仅 N++ 并更新徽标；可在当前轮结束后顺带提示（可配）。
   - 若设备 WS 已断开（深待机/断网）：无法推送，N 待重连后刷新；提示延后到下次唤醒。
3. **唤醒词（从 Idle 唤醒）且 N>0**：播提示 TTS“你有 N 条未读消息，说‘播放消息’收听”→ 自动进入聆听。（`message.hint-on-wake:true` 可关）
   - 唤醒且 N=0：正常唤醒→聆听，无提示。
4. **“播放消息”指令（聆听中）**：用户说“播放消息 / 播放留言 / 读消息”→ ASR → LLM 服务端工具 `play_pending_messages` → 服务端按时间顺序播报所有 `APP_TO_DEVICE + UNREAD` 消息（原声 opus + 屏显文字）→ 逐条置 READ → N→0 → 播毕回待机。
   - 多条顺序播，用户可唤醒词打断(barge-in)停止。
   - **不说“播放消息”**：说别的走正常对话；静音超时回待机；**N 永久保留**，不自动清零、不自动播。

### 5.3 小程序状态机

- **主页徽标**：显示“N 条待读消息”（N = `DEVICE_TO_APP + UNREAD`）。N>0 时红点/角标。
- **点击进入** `pages/device/voice-messages.vue`：列表（设备→我 / 我→设备 方向标识）→ 点条目 → 播放音频(opus→mp3) + 显示 ASR 文字 → 置 READ。
- 新消息时若页面前台：轮询刷新（3-5s）；离线时微信订阅消息通知。

### 5.4 设备 → 小程序 语音消息（发送侧）

- 触发：用户对设备说“给小程序发个消息：明天我过来”→ ASR → LLM 工具 `send_voice_message_to_app(content)`。
- 复用本轮 opus 快照（`triggerReply` 的 snapshot）+ content → `VoiceMessageService.fromDeviceTurn`：
  1. 存 opus 帧落盘（worker `/internal/speech/voice/save-opus`）。
  2. 写 `voice_message(direction=DEVICE_TO_APP, status=UNREAD)` + 一条 `chat_message`。
  3. TTS 回执设备“已发给小程序”。
  4. 小程序主页徽标 +1（轮询/订阅通知）。
- 固件零改动。

### 5.5 小程序 → 设备 语音消息（发送侧）

1. 小程序录音 mp3（复用 `voice.vue` 的 `getRecorderManager`）。
2. `POST /api/v1/voice-messages`（file + deviceId）：服务端 `asr` 得文本 → 存 mp3 → 写 `voice_message(direction=APP_TO_DEVICE, status=UNREAD)`。
3. **不自动播报**。投递“提示”而非内容：
   - 设备在线(Idle)：推 `notification{kind:voice_message, unread:N}` + 提示 TTS → 进聆听（等“播放消息”）。
   - 设备在线(对话中)：N++，不打断；轮结束后顺带提示。
   - 设备离线：仅入库；设备重连/唤醒时按 §5.2 规则 2/3 提示。
4. 设备说“播放消息”时，服务端用 worker `/internal/speech/audio-to-opus-frames`（`audio_file_to_opus_frames`）把 mp3 转 opus 帧逐条推播，置 READ。

### 5.6 语音消息接口（小程序）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/v1/voice-messages` | 上传语音(file+deviceId) |
| GET | `/api/v1/voice-messages?deviceId=&direction=&status=&since=` | 列表/增量 |
| GET | `/api/v1/voice-messages/unread-count?deviceId=` | 主页徽标计数 |
| GET | `/api/v1/voice-messages/{id}/audio` | 下载音频(opus→mp3) |
| POST | `/api/v1/voice-messages/{id}/read` | 标记已读 |

---

## 6. 设备 WebSocket 协议扩展

```jsonc
// (1) 新消息提示（不播内容，只提示+计数）服务端→设备
{"type":"notification","payload":{"kind":"voice_message","unread":3,"hint":"收到一条新消息，说播放消息即可收听"}}
//   固件收到：短提示音 + 把 hint 作为 TTS 播报 → 自动聆听；屏显更新 N

// (2) 待读徽标同步（计数变化时）服务端→设备
{"type":"notification","payload":{"kind":"unread_count","unread":3}}

// (3) 播放待读消息：复用 tts 链路逐条推原声（仅当用户说“播放消息”触发）
{"type":"tts","state":"start"}
{"type":"tts","state":"sentence_start","text":"[小程序留言] 明天我过来"}
<binary opus 帧(小程序原声)...>
{"type":"tts","state":"stop"}
//   多条则重复 start..stop；播完服务端置 READ 并发 unread_count=0

// (4) 提醒播报：复用 tts 链路（到点自动，与消息无关）
{"type":"tts","state":"start"}
{"type":"tts","state":"sentence_start","text":"提醒：该喝水了"}
<binary opus 帧...>
{"type":"tts","state":"stop"}
```

设备→服务端：无需新 type。“播放消息”经现有 `listen`+`SendAudio`→ASR→LLM 工具 `play_pending_messages` 触发。

---

## 7. 设备会话索引（推送寻址）

`XiaozhiWebSocketHandler.sessions` 当前按 WS `session.getId()` 索引。新增按 deviceId 索引：

```java
private final Map<String, DeviceSession> byDeviceId = new ConcurrentHashMap<>();
// afterConnectionEstablished: byDeviceId.put(device.getDeviceId(), ds);
// afterConnectionClosed: byDeviceId.remove(ds.device.getDeviceId());
public DeviceSession findByDeviceId(String deviceId) { return byDeviceId.get(normalize(deviceId)); }
public boolean isOnline(String deviceId) { return byDeviceId.containsKey(normalize(deviceId)); }
```

推送门面 `DevicePushService`：
- `pushTts(deviceId, text)`：在线→播报(提醒用)；离线→false。
- `pushNotification(deviceId, kind, unread, hint)`：在线→发 `notification`(消息提示，**不播内容**)；离线→false(调用方落库等重连)。
- `playPendingMessages(deviceId)`：在线→逐条推 opus 原声 + 置 READ；离线→false。
- 所有推送经 `ds.submit(...)`/持锁串行化，复用 epoch 机制避免与对话竞争。

---

## 8. 后端模块划分与改造点

新增包 `com.jiaoyou.emotion.reminder` 与 `com.jiaoyou.emotion.voicemsg`：

```
reminder/
  ReminderEntity, ReminderRepository, ReminderService, ReminderScheduler, ReminderController, ReminderModels
voicemsg/
  VoiceMessageEntity, VoiceMessageRepository, VoiceMessageService, VoiceMessageController
```

改造：
1. `EmotionBackendApplication`：加 `@EnableScheduling`。
2. `XiaozhiWebSocketHandler`：`byDeviceId` 索引 + `pushTts/pushNotification/playPendingMessages`；`collectTools` 合并服务端工具；`ToolExecutor` 路由；唤醒(`listen start/detect`)时若 N>0 按 §5.2 规则 3 插提示。
3. `ChatService`：小程序发送链路注入工具集。
4. `speech-worker/main.py`：新增 `/internal/speech/audio-to-opus-frames`(mp3→opus)、`/internal/speech/voice/save-opus`(存 opus)；`SpeechWorkerClient` 加对应方法。
5. `WechatNotifyService`：离线时发订阅消息（提醒/新留言）。

服务端工具路由（伪码）：

```java
ToolExecutor executor = (name, args) -> {
  switch (name) {
    case "create_reminder":         return reminderService.createFromTool(userId, deviceId, args);
    case "list_reminders":          return reminderService.listAsTool(userId);
    case "cancel_reminder":         return reminderService.cancelAsTool(userId, args);
    case "send_voice_message_to_app": return voiceMessageService.fromDeviceTurn(userId, deviceId, args, turnAudioFrames);
    case "play_pending_messages":   return voiceMessageService.playPendingOnDevice(userId, deviceId); // 推原声+置READ
    default: return callMcpTool(ds, name, args);
  }
};
```

> `play_pending_messages` 在设备侧执行：服务端查 `APP_TO_DEVICE+UNREAD` → 逐条转 opus 推送 → 置 READ → 推 `unread_count=0`。无消息时回执“暂时没有新消息”。

---

## 9. 固件改动点（esp32-main）

1. **常电保持 WS 常连（关键）**：把“无语音超时→`closeSession` 断开 WS”改为“→进入 Idle 显示，保持 WS”，使服务端能推 `notification`。仅长时空闲(如 `activation-timeout-ms`)或断电才真正断开。否则新消息提示无法送达。
2. **Idle 屏显徽标**：`display` 在 Idle 画“待读 N 条留言”（N 来自 `notification.unread`，缓存 NVS）。
3. **`OnIncomingJson` 增 `notification` 分支**：
   - `kind=voice_message`：短提示音 + 把 `hint` 文本走 TTS 播报 → 结束后自动聆听。
   - `kind=unread_count`：仅更新屏显 N。
4. **“播放消息”意图**：无需固件识别；经 ASR→LLM 工具 `play_pending_messages` 处理。固件照常聆听即可。
5. 提醒播报 / 小程序留言原声播放：**零改动**（复用 `tts`+`OnIncomingAudio`）。
6. （可选）深待机低功耗场景：设备 RTC 定时唤醒自连拉取遗漏（二期）。

---

## 10. 小程序改动点（frontend-uniapp）

1. 主页 `pages/index/index.vue`：加“待读消息 N”徽标（调 `/api/v1/voice-messages/unread-count`，进入/下拉刷新时更新）。
2. 新页 `pages/device/voice-messages.vue`：双向列表；上传录音(`POST /api/v1/voice-messages`)、播放(`.../audio`)、标记已读、轮询增量。
3. 新页 `pages/device/reminders.vue`：提醒列表/取消/完成。
4. `chat/voice.vue`：录音后由后端 LLM 工具判定意图（设提醒/发留言/普通聊天），前端可不感知。
5. `common/api.js`：加 `uploadFileRequest('/api/v1/voice-messages', ...)` 与各 REST 封装。
6. 订阅消息：`uni.requestSubscribeMessage` 申请“提醒/新留言”通知授权。

---

## 11. 配置项（application.yml 增量）

```yaml
reminder:
  scan-ms: 15000
  catchup-max: 3
  missed-ttl-min: 60
message:
  hint-on-wake: true        # 唤醒时若有待读则提示
  hint-on-arrival: true     # 新消息到达(Idle)则提示+聆听
  chime-on-arrival: true    # 新消息短提示音
  max-playback: 20          # 单次“播放消息”最多播报条数
device:
  idle-keep-ws: true        # 无语音超时不断开WS，转Idle常连
  push:
    tts-confirm-timeout-ms: 3000
wechat:
  notify:
    enabled: true
    templates:
      reminder: <templateId>
      voice-message: <templateId>
```

---

## 12. 风险与边界

- **设备须常电在线收提示**：深待机/断网设备收不到 `notification`，提示延后到重连/唤醒；N 缓存 NVS 仍可显示。低功耗场景走二期 RTC 唤醒。
- **WS 常连 vs 断开**：本方案要求 `idle-keep-ws:true`（无语音超时不断开）。若保持原“超时断开”，则新消息只能等唤醒提示，待读徽标靠 NVS 上次值。
- **不打断对话**：新消息在对话中只 N++，不插播，避免干扰当前轮；轮结束后顺带提示（可配）。
- **抢占安全**：提醒播报与“播放消息”均复用 epoch 打断机制，注意勿与“回复一半待命”修复冲突（各自独立 epoch，播完恢复聆听）。
- **时间解析**：依赖 LLM 输出 ISO，服务端二次校验时区/过期；模糊时间回执确认。
- **音频体积**：语音消息限时长(≤30s)；小程序播放统一 mp3。
- **MVP 实时性**：小程序用轮询+订阅消息；体验不足再上 SSE/WS（可改造 stub `DeviceWebSocketHandler` `/ws/v1/devices`）。

---

## 13. 实施阶段

1. **P0 提醒闭环**：`reminder` 表+实体+`ReminderService`+`create_reminder` 工具+设备合并工具+`@EnableScheduling`+`ReminderScheduler`+`byDeviceId` 索引+`pushTts`+小程序列表接口。两端语音各设一条提醒并到点播报。
2. **P0 设备→小程序语音**：`voice_message` 表+`VoiceMessageService.fromDeviceTurn`+`send_voice_message_to_app` 工具+小程序主页徽标+列表/播放+离线订阅通知。
3. **P0 小程序→设备语音（状态感知）**：`/api/v1/voice-messages` 上传+`pushNotification`(只提示不播内容)+固件 `notification` 分支+Idle 徽标+`play_pending_messages` 工具+worker `audio-to-opus-frames`+`idle-keep-ws`。
4. **P1 增强**：唤醒提示、重连补提示、订阅消息、多条顺序播放与打断。
5. **P2**：小程序 SSE/WS 实时推送、设备 RTC 唤醒低功耗、提醒/消息可视化编辑。

---

## 附：关键文件落点速查

| 事项 | 文件 |
|---|---|
| 加 `@EnableScheduling` | `backend/.../EmotionBackendApplication.java` |
| 设备索引+推送门面(notification/play/tts) | `backend/.../device/XiaozhiWebSocketHandler.java` |
| 工具合并/路由(含 play_pending_messages) | `XiaozhiWebSocketHandler.collectTools`/`streamSpeakReply` |
| 唤醒插提示 | `XiaozhiWebSocketHandler.handleListen` |
| 小程序带工具发送 | `backend/.../chat/ChatService.java`、`ChatController.java` |
| 提醒调度 | 新增 `backend/.../reminder/ReminderScheduler.java` |
| 语音消息/待读状态 | 新增 `backend/.../voicemsg/*` |
| opus 转码/存盘端点 | `speech-worker/main.py`、`opus_codec.py` |
| 小程序主页徽标/消息页 | `frontend-uniapp/src/pages/index/index.vue`、`pages/device/voice-messages.vue` |
| 固件 Idle 常连/徽标/notification | `esp32-main/main/application.cc`、`display/*` |

## 14. 提醒投递模型修订（设备主动检查 + 唤醒播报）

> 取代 §4.3 的服务端 `@Scheduled` 自动推送。新模型：**设备每 5 分钟主动检查**（仅对"新到期"提示一次"有提醒需要播报吗？"，不自动播内容）；**唤醒时主动播报所有未播提醒**；**未播的历史提醒不重复提示**。允许改固件，但逻辑放公共代码，换设备刷同版固件即用；未刷固件的设备仍能在唤醒时收到播报（服务端兜底）。

### 14.1 状态机
- `PENDING`：未到期。
- `NOTIFIED`：已到期且已被设备 5 分钟检查提示过一次（仍未播）。
- `PLAYED`：已播报（非重复则终态；重复则算下次 fire_at→`PENDING`）。
- `CANCELLED`。
- "新到期" = `PENDING` 且 `fire_at<=now`（尚未 NOTIFIED）。
- "未播" = (`PENDING` 或 `NOTIFIED`) 且 `fire_at<=now` 且未 `PLAYED`。

### 14.2 三条行为规则
1. **设备每 5 分钟主动检查（固件驱动）**：设备空闲/待机时 5 分钟定时器触发→连 WS 发 `listen detect` 带 `reminder_prompt:true`。服务端查"新到期"：无→静默关会话回待机（不打扰）；有→置 `NOTIFIED` + pushTts「你有 N 条提醒需要播报吗？」→ 设备自动进聆听。用户说"播放/听"→ `play_due_reminders` 工具播报未播并置 `PLAYED`；说"不用"或静音→回待机，提醒仍未播（转为历史）。
2. **唤醒时主动播报（服务端，无需改固件）**：用户唤醒→`listen detect`（无 reminder_prompt）→服务端查"未播"：有→pushTts 逐条播报清楚 + 置 `PLAYED`，再进问候/聆听；无→正常问候。
3. **未播历史提醒不重复提示**：5 分钟检查只返回"新到期"(`PENDING`→`NOTIFIED`)，已 `NOTIFIED` 的不再提示；它们只在唤醒时被播报。→ 满足"历史未清提醒设备不主动重复提示"。

### 14.3 与现有实现的关系
- 保留：`create_reminder`/`list_reminders`/`cancel_reminder` 工具、`reminders` 表、小程序管理接口、`pushTts`。
- 移除：`ReminderScheduler` 的自动 pushTts（§4.3 的到点自动播报）。`pushTts` 改由"唤醒播报"和"播放工具"触发，不再由定时器触发。
- 新增：`NOTIFIED` 状态及服务方法；`handleListen` 的 `detect` 分支注入"唤醒播报"与 `reminder_prompt` 分支；`play_due_reminders` 工具。
- 用户级归属：投递按 `userId`（由设备绑定解析），不再锁 `device_id`；`device_id` 字段保留为"创建设备"参考。→ 换设备后新设备绑定同一用户即继承未播提醒，正常使用。

### 14.4 服务端改动（`backend`）
- `ReminderEntity`：`status` 取值集增加 `NOTIFIED`（无需改表结构，仍是 varchar）。
- `ReminderService`：
  - `findNewlyDueAndNotify(userId)`：`status=PENDING AND fire_at<=now` → 置 `NOTIFIED`，返回列表（供 5 分钟检查）。
  - `findUnplayed(userId)`：`status IN(PENDING,NOTIFIED) AND fire_at<=now`，返回列表（供唤醒播报/播放工具）。
  - `markPlayed(ids)`：→`PLAYED`；重复则算下次 fire_at 并置 `PENDING`。
- `XiaozhiWebSocketHandler.handleListen` 的 `detect` 分支（现 L197-214）改写：
  - 读取 `reminder_prompt` 布尔。
  - `reminder_prompt=true`：`findNewlyDueAndNotify`；空→发 `tts stop` + `closeSession` 回待机；非空→pushTts「你有 N 条提醒需要播报吗？」+ `startVad` 聆听。
  - 普通 `detect`：先 `findUnplayed`；非空→`ds.submit` 逐条 pushTts 播报 + `markPlayed`，再走原问候/聆听；空→原逻辑（问候/绑定提示）。
  - `bargeinResume`（打断恢复）分支保持原样，不打断式插播。
- 新工具 `play_due_reminders`（并入 `buildServerTools`，路由到 `voiceMessageService` 同级的新方法或 `reminderService.playDueOnDevice`）：查未播→逐条 TTS 播报→`markPlayed`；无则回执"暂时没有新提醒"。
- `ReminderScheduler`：删除自动推送；可选保留一个慢速清理（超 `reminder.missed-ttl-min` 的 `NOTIFIED` 标 `PLAYED` 防无限堆积）——本期可不做。
- 配置：`reminder.poll-interval-ms:300000`（固件侧常量，也可由服务端 hello 下发）。

### 14.5 固件改动（`esp32-main/main`，公共代码，保证可移植）
- `application.cc`：新增 5 分钟软件定时器（FreeRTOS `xTimer`），仅在待机/空闲（非对话中）触发。
- 触发时：若不在对话，发起一次"提醒检查唤醒"——复用现有 WS 连接流程，连上后发 `{"type":"listen","state":"detect","reminder_prompt":true}`。
- `protocols/protocol.*`：`SendStartListening`/detect 消息增 `reminder_prompt` 布尔字段（向后兼容，旧服务端忽略该字段）。
- 可移植性：逻辑全在 `application.cc` 与 `protocol`，**不进任何 `boards/*`**；所有板型自动具备。换设备只需刷同版固件。
- 低功耗板：深睡时用 RTC 定时唤醒做检查（板级 `sleep_timer`/`power_manager` 可复用）；常电板保持 WiFi + 软定时即可。本期默认按常电实现，深睡板标注为板级适配项。
- 优化（后续可选）：先用轻量 REST `GET /api/v1/device/reminders/poll` 查计数，仅 >0 时才开 WS 提示，减少空闲时 WS 建连。本期先按"开 WS 检查"实现。

### 14.6 时序
```
[5 分钟检查]
  设备定时器(空闲) -> 连 WS -> detect{reminder_prompt:true}
  服务端 findNewlyDueAndNotify:
    空 -> tts stop -> closeSession -> 待机（静默不打扰）
    有 -> NOTIFIED -> pushTts"你有 N 条提醒需要播报吗？" -> 自动聆听
      用户"播放" -> ASR -> LLM -> play_due_reminders -> 逐条 TTS + PLAYED
      用户"不用"/静音 -> 待机（未播，留待唤醒）

[唤醒]
  用户唤醒 -> detect（无 reminder_prompt）
  服务端 findUnplayed:
    有 -> pushTts 逐条播报清楚 + PLAYED -> 问候/聆听
    无 -> 正常问候 -> 聆听
```

### 14.7 可移植性结论
- 唤醒播报（规则 2）纯服务端，任何设备（含未刷固件）唤醒即收提醒——换设备最低保障。
- 5 分钟主动提示（规则 1）需固件；逻辑在公共代码，刷同版固件到任意板型即生效。
- 提醒数据用户级存储，换设备绑定同用户即继承未播；状态机服务端全局，多设备不重复提示/播报。

### 14.8 落地步骤（待确认后实施）
1. 服务端：加 `NOTIFIED` 与三个查询方法；改写 `handleListen detect`（唤醒播报 + reminder_prompt 分支）；加 `play_due_reminders` 工具；停用 `ReminderScheduler` 自动推送。编译验证（这步不依赖固件，先上线后唤醒播报即生效）。
2. 固件：`application.cc` 加 5 分钟定时器 + `reminder_prompt` detect；`protocol` 加字段。刷一台设备联调 5 分钟主动提示。
3. 联调：设一条 1 分钟后提醒→验证 5 分钟检查提示"需要播报吗"→说"播放"播报；再设一条→不播放→唤醒→自动播报；确认历史未播不被 5 分钟重复提示。
