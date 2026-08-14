# ESP32 设备说话时打断（Barge-in）技术方案

> 参考实现：`F:\mypythonPro\pythonproject\xiaozhi-esp32-server-main\xiaozhi-esp32-server-main\main\xiaozhi-server`
> 本方案适用于当前项目 `D:\pythonproject\JiaoyouApp`（Java backend + Python speech-worker + ESP32 固件）的分布式架构。

---

## 1. 目标与边界

### 1.1 目标

- 让用户在 ESP32 设备**正在播放 TTS 语音（设备处于 `kDeviceStateSpeaking`）时**，能够通过以下方式打断并立即开始新一轮对话：
  - 唤醒词打断（说唤醒词，设备侧发起）。
  - 语音打断（直接说话，服务端 VAD 检测，需 AEC 支持）。
  - 物理按键打断（已有能力，本方案补齐服务端联动）。
- 打断后：服务端立即停止发送剩余 TTS 帧、清空待播队列、通知设备停止播放；随后无缝进入新一轮听音。
- 复用现有 `XiaozhiWebSocketHandler` 的 `abort`/`aborted`/`sendTtsFrames` 机制，最小化改动。

### 1.2 不做或延后

- 不重写 ESP32 固件的音频采集/播放/唤醒词引擎，仅依赖固件既有能力（AFE 唤醒词、AEC 实时模式）。
- 第一阶段不引入流式 LLM/流式 TTS（当前为整句 TTS）。流式化后打断可更精细（按句中断），但本方案先保证整句可被打断。
- 不替换 RMS 能量 VAD 为神经 VAD（如 silero）作为必选项；作为可选增强项列出。

---

## 2. 参考方案（xiaozhi-server）打断机制剖析

参考方案是单体 Python 服务，打断由**服务端 VAD 在 TTS 期间检测人声**触发，核心三件套：状态标志 + 打断处理 + 队列清空。

### 2.1 关键状态标志

`xiaozhi-server/core/connection.py:86-87`：

```python
self.client_abort = False       # 打断标志：置 True 后中断 LLM 流式与 TTS 发送循环
self.client_is_speaking = False # 设备是否正在播放 TTS
```

- `client_is_speaking`：在 ASR 完成、开始 TTS 时置 `True`（`sendAudioHandle.py` 的 `send_stt_message`）；TTS 播放结束发 `tts stop` 时置 `False`（`send_tts_message` 的 `state=="stop"` 分支）。
- `client_abort`：每轮对话 `chat()` 开始时重置为 `False`（`connection.py:739`）。

### 2.2 打断检测：TTS 期间的人声 VAD

`xiaozhi-server/core/handle/receiveAudioHandle.py:24-33`：

```python
async def handleAudioMessage(conn, audio):
    have_voice = conn.vad.is_vad(conn, audio)        # 对每一帧上行音频做 VAD
    ...
    if have_voice:
        if conn.client_is_speaking:                  # 设备正在说话时检测到人声 → 打断
            await handleAbortMessage(conn)
    await conn.asr.receive_audio(conn, audio, have_voice)
```

> 关键前提：设备在 `kListeningModeRealtime`（AEC 开启）时，**即使处于 Speaking 状态也持续上行音频**，服务端才能在 TTS 期间做 VAD。AEC 负责消除设备自身播放的 TTS，避免"自激"误判。

### 2.3 打断处理：abortHandle

`xiaozhi-server/core/handle/abortHandle.py`：

```python
async def handleAbortMessage(conn):
    conn.client_abort = True          # 1) 中断 LLM 流式循环(connection.py:742)与 TTS 发送循环(sendAudio)
    conn.clear_queues()               # 2) 清空 TTS 文本队列 + 音频队列（丢弃待播内容）
    await conn.websocket.send(        # 3) 通知设备立即停止播放
        json.dumps({"type": "tts", "state": "stop", "session_id": conn.session_id}))
    conn.clearSpeakStatus()           # 4) client_is_speaking = False
```

### 2.4 打断检查点

- LLM 流式循环：`connection.py:742` `if self.client_abort: break` —— 停止生成后续回复文本。
- TTS 帧发送循环：`sendAudioHandle.py` 的 `sendAudio()` `if conn.client_abort: break` —— 停止发送剩余 Opus 帧。

### 2.5 参考方案小结

打断 = **"播放中持续收音 + VAD 检人声 + 置标志/清队列/发 stop"** 的组合。本质是全双工 + 服务端决策。

---

## 3. 当前项目（JiaoyouApp）现状与差距

### 3.1 架构差异

| 维度 | xiaozhi-server（参考） | JiaoyouApp（当前） |
|------|----------------------|-------------------|
| 形态 | 单体 Python | Java backend + Python speech-worker + ESP32 固件 |
| VAD | 内置，逐帧内联执行 | 服务端定时轮询 `ds.frames`，调用 speech-worker `/internal/speech/vad`（RMS 能量法，`speech-worker/main.py:249-271`） |
| TTS | 流式按句发送 Opus | 整句 TTS：`speechWorkerClient.ttsOpusFrames(reply)` 一次性拿全部帧，按 60ms 节奏发（`XiaozhiWebSocketHandler.sendTtsFrames`） |
| 打断标志 | `client_abort` | `DeviceSession.aborted`（`XiaozhiWebSocketHandler.java`） |

### 3.2 现有打断相关代码

`backend/.../device/XiaozhiWebSocketHandler.java`：

- `handleAbort(DeviceSession ds)`：收到设备 `{"type":"abort"}` 时，置 `ds.aborted=true`、`stopVad`、发 `tts stop`。**已存在，是按键/唤醒词打断的入口。**
- `sendTtsFrames(...)`：发送循环中 `if (ds.aborted) break;` —— 打断检查点已具备。
- `speakReply(...)`：ASR→chat→TTS；多处 `if (ds.aborted) return;` 提前退出；`finally` 中重启 VAD。
- `vadTick(...)`：`if (!ds.vadActive || ds.replying || !ds.session.isOpen()) return;` —— **回复期间 VAD 关闭，无法在 TTS 期间检测人声。**
- `handleBinaryMessage(...)`：仅把上行 Opus 帧追加进 `ds.frames`，**不区分是否在播放 TTS，不做打断检测。**

### 3.3 差距清单

1. **无"播放中 VAD"**：`vadTick` 在 `replying=true` 时直接返回，TTS 期间人声无法被服务端发现 → 无法做语音打断。
2. **`handleBinaryMessage` 无状态感知**：上行帧无差别入队，缺少"设备是否在播放"的判定与 barge-in 分流。
3. **`handleAbort` 不清队列**：参考方案有 `clear_queues()` 丢弃待发 TTS；当前仅靠 `aborted` 标志在发送循环里 break，但 `ttsOpusFrames` 是一次性返回全部帧，已解码帧仍在内存中（影响有限，但不彻底）。
4. **缺少"打断即转听"的一体化编排**：打断后应立即进入新一轮听音，当前依赖固件收到 `tts stop` 后自行回到 `kDeviceStateListening` 再发 `listen start`，服务端被动等待，存在竞态。
5. **能量 VAD 易被 TTS 自激**：未启用 AEC 时，设备麦克风会采集到自身扬声器播放的 TTS，RMS 超 threshold 即误判打断 → 必须 AEC 或设备侧决策。

### 3.4 ESP32 固件既有打断能力（关键）

`esp32-main/main/application.cc`：

- **唤醒词打断**（`OnWakeWordDetected`，`application.cc:613-614`）：
  ```cpp
  } else if (device_state_ == kDeviceStateSpeaking) {
      AbortSpeaking(kAbortReasonWakeWordDetected);
  }
  ```
  设备在 Speaking 状态下检测到唤醒词 → `aborted_=true` + `SendAbortSpeaking(reason)`，发送 `{"type":"abort","reason":"wake_word_detected"}`（`protocol.cc:35-38`）。

- **Speaking 状态的唤醒词开关**（`SetDeviceState(kDeviceStateSpeaking)`，`application.cc:676-683`）：
  ```cpp
  case kDeviceStateSpeaking:
      if (listening_mode_ != kListeningModeRealtime) {
          audio_service_.EnableVoiceProcessing(false);
  #if CONFIG_USE_AFE_WAKE_WORD
          audio_service_.EnableWakeWordDetection(true);   // AFE：说话时仍可唤醒
  #else
          audio_service_.EnableWakeWordDetection(false);  // 非 AFE：说话时关闭唤醒
  #endif
      }
  ```
  即：**只有 `CONFIG_USE_AFE_WAKE_WORD` 开启时，设备在播放 TTS 时仍能被唤醒词打断；否则说话期间唤醒词关闭。**

- **AEC 实时模式**（`ToggleChatState`/`StartListening`，`application.cc:257,294`）：`aec_mode_==kAecOn` 时使用 `kListeningModeRealtime`，该模式下 Speaking 状态**不关闭语音处理**（`listening_mode_ != kListeningModeRealtime` 守卫），设备持续上行音频 → 服务端可做 VAD 打断。

- **收到 `tts stop` 的状态迁移**（`application.cc:417-425`）：Speaking 状态收到 `tts stop` → auto/realtime 模式回到 `kDeviceStateListening`（会 `SendStartListening`），manual 模式回到 `kDeviceStateIdle`。

> 结论：固件已具备两条打断通路（AFE 唤醒词 / AEC 实时 VAD），服务端只需正确响应即可。

---

## 4. 总体方案

采用**分层、按设备能力自适应**的策略，三条打断通路并存，服务端统一收敛到 `handleAbort`：

```mermaid
flowchart TD
    U[用户在设备说话时打断] --> A{打断方式}
    A -->|说唤醒词| B[设备 AFE 检测\n发 abort reason=wake_word_detected]
    A -->|直接说话| C[设备 AEC 实时模式\n持续上行音频]
    A -->|按物理键| D[设备发 abort reason=none]

    B --> E[服务端 handleAbort]
    D --> E
    C --> F[服务端 Barge-in VAD\n播放期间检人声]
    F -->|检测到人声| E

    E --> G[置 aborted=true\n清待发 TTS\n发 tts stop]
    G --> H[设备停止播放\n回到 Listening]
    H --> I[服务端进入新一轮听音\nstartVad]
```

### 4.1 方案 A：唤醒词打断（推荐首选，零固件改动）

- **前提**：固件开启 `CONFIG_USE_AFE_WAKE_WORD`（ESP32-S3 with AFE 推荐）。
- **流程**：用户说唤醒词 → 设备发 `{"type":"abort","reason":"wake_word_detected"}` → 服务端 `handleAbort` → 置 `aborted`、发 `tts stop`、清队列 → 设备回到 Listening → 服务端 `startVad` 进入新一轮。
- **优点**：服务端几乎无需新增逻辑（`handleAbort` 已存在）；无 TTS 自激问题（设备侧 AFE 已做回声处理）；体验明确（需说唤醒词）。
- **改动**：仅增强 `handleAbort`（清队列 + 主动转听），见 §5。

### 4.2 方案 B：服务端语音打断（AEC 实时模式，需固件 AEC）

- **前提**：固件 `aec_mode_==kAecOn`、`kListeningModeRealtime`，设备在 Speaking 期间持续上行音频且 AEC 已消除自身 TTS。
- **流程**：TTS 播放期间，服务端对上行帧运行 **Barge-in VAD**（与正常听音 VAD 复用 `/internal/speech/vad`，但用更高 threshold + 连续确认），检测到人声 → 触发 `handleAbort` → 同方案 A 后续。
- **优点**：无需说唤醒词，自然语音打断，体验最佳。
- **风险**：AEC 不彻底时易误判（TTS 残留被当人声）；RMS 能量法抗噪弱。
- **改动**：新增"播放中 VAD"分支与状态机，见 §5.3、§6。建议同时引入神经 VAD 作为可选增强（§7.2）。

### 4.3 方案 C：按键打断（已有，补齐联动）

- **前提**：用户按设备物理键 → `ToggleChatState` 在 Speaking 状态调用 `AbortSpeaking(kAbortReasonNone)`（`application.cc:259-262`）→ 发 `{"type":"abort"}`。
- **改动**：与方案 A 共用 `handleAbort`，无额外工作。

---

## 5. 后端改动设计（XiaozhiWebSocketHandler）

### 5.1 状态机增强

在 `DeviceSession` 增加显式的"播放中"语义，统一驱动 barge-in：

```
DeviceSession 新增/调整字段：
  volatile boolean speaking = false;   // 是否正在向设备发送 TTS（等价参考方案的 client_is_speaking）
  volatile boolean bargeinVadEnabled = false; // 是否启用播放中 VAD（仅 AEC 设备）
  volatile int    bargeinVoiceStreak = 0;     // 连续命中帧数（去抖）
```

状态流转：

- `sendTtsState(ds,"start")` 时 `speaking=true`；若设备支持 AEC（由 hello/OTA 上报或配置），置 `bargeinVadEnabled=true`。
- `sendTtsState(ds,"stop")` 时 `speaking=false; bargeinVadEnabled=false; bargeinVoiceStreak=0`。
- `handleAbort` 时同上复位。

### 5.2 handleAbort 增强（收敛统一入口）

参考 `abortHandle.py` 的四步，强化现有 `handleAbort`：

```java
private void handleAbort(DeviceSession ds) {
    log.info("xiaozhi_abort sid={}", ds.sessionId);
    ds.aborted = true;
    ds.speaking = false;
    ds.bargeinVadEnabled = false;
    stopVad(ds);
    clearPendingTts(ds);                 // 新增：清空待发 TTS 帧/取消进行中的 ttsOpusFrames 请求
    sendTtsState(ds, "stop", null);      // 通知设备立即停止播放
    // 主动转听：不等设备 listen start，直接进入新一轮听音
    enterListening(ds, /*fromBargein*/ true);
}
```

`clearPendingTts`：因当前 `ttsOpusFrames` 是同步整句返回，需在 `speakReply` 中将"取帧→发送"改为可中断：取帧后若 `aborted` 则直接丢弃（已有 `if(ds.aborted) return`，补一处丢弃即可）。后续流式化时此处改为取消 future。

`enterListening`：封装"复位 VAD 状态 + startVad"，避免与 `speakReply.finally` 重复触发（用 `replying`/`speaking` 标志去重）。

### 5.3 播放中 Barge-in VAD（方案 B 核心）

改造 `handleBinaryMessage` 与 `vadTick`，使 TTS 期间也能检测人声：

```java
@Override
protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) {
    DeviceSession ds = sessions.get(session.getId());
    if (ds == null) return;
    byte[] bytes = ...;
    synchronized (ds) {
        if (ds.frames.size() < MAX_FRAMES) ds.frames.add(bytes);
    }
    // 新增：播放中且启用 barge-in 时，触发一次轻量 VAD 检查（异步，避免阻塞收帧）
    if (ds.speaking && ds.bargeinVadEnabled) {
        ds.submit(() -> checkBargein(ds));
    }
}
```

`checkBargein` 逻辑（去抖 + 高阈值，防 TTS 残留误判）：

```java
private void checkBargein(DeviceSession ds) {
    List<byte[]> recent = drainRecentFrames(ds, /*maxN*/5);   // 取最近若干帧
    if (recent.isEmpty()) return;
    Map<String,Object> r = speechWorkerClient.vad(encode(recent), bargeinThreshold); // bargeinThreshold > vadThreshold
    boolean voice = Boolean.TRUE.equals(r.get("voice"));
    synchronized (ds) {
        if (!ds.speaking || ds.aborted) return;               // 状态已变，放弃
        if (voice) {
            if (++ds.bargeinVoiceStreak >= BARGEIN_CONFIRM_FRAMES) { // 连续命中 N 帧确认
                log.info("xiaozhi_bargein_detected sid={} streak={}", ds.sessionId, ds.bargeinVoiceStreak);
                handleAbort(ds);                              // 触发打断 + 转听
            }
        } else {
            ds.bargeinVoiceStreak = 0;
        }
    }
}
```

参数建议（`application.yml`）：

```yaml
device:
  bargein:
    enable: true                # 总开关；AEC 设备才真正生效
    threshold: 600              # 高于 vad.threshold(250)，抗 TTS 残留
    confirm-frames: 3           # 连续命中帧数（约 3*poll 间隔）去抖
    min-speaking-ms: 800        # TTS 播放多久后才允许打断，避免刚开口即断
```

### 5.4 sendTtsFrames 节奏与可中断

当前 `sendTtsFrames` 用 `Thread.sleep(60ms)` 节流并在循环内查 `ds.aborted`，已满足"快速停止发送"。两点微调：

- 发送前再次 `if (ds.aborted) break;`（已有，保留）。
- `aborted` 后立即 `return`，不再发 `tts stop`（`tts stop` 由 `handleAbort` 统一发，避免重复）。

### 5.5 hello/能力协商

在 `handleHello` 回复中或 OTA 配置里，让服务端知道设备是否启用 AEC/AFE：

- 方案 1（推荐）：OTA 接口已下发 websocket 配置，可由后端按 device profile 静态配置 `bargein.enable`（哪些设备型号开 AEC）。
- 方案 2：扩展 hello 协议，设备上报 `features.aec` / `features.wake_word`，服务端据此开 barge-in VAD。需轻量改固件 hello 消息（可选）。

---

## 6. 协议时序

### 6.1 唤醒词打断（方案 A）

```mermaid
sequenceDiagram
  participant D as ESP32
  participant B as Backend(WS Handler)
  participant S as Speech-Worker
  participant L as LLM/ChatService

  Note over D: 正在播放 TTS (Speaking)
  D->>D: AFE 检测到唤醒词
  D->>B: {"type":"abort","reason":"wake_word_detected"}
  B->>B: handleAbort: aborted=true, speaking=false, clearPendingTts
  B-->>D: {"type":"tts","state":"stop"}
  D->>D: 停止播放, 回到 Listening
  B->>B: enterListening -> startVad
  Note over D: 用户开始说话
  D->>B: listen start + Opus frames
  B->>S: /internal/speech/vad (轮询)
  S-->>B: voice=true (end-of-speech)
  B->>B: triggerReply
  B->>S: /internal/speech/asr/opus-frames
  S-->>B: text
  B->>L: chat -> reply
  B-->>D: stt + tts start + Opus + tts stop
```

### 6.2 服务端语音打断（方案 B，AEC）

```mermaid
sequenceDiagram
  participant D as ESP32(AEC,Realtime)
  participant B as Backend
  participant S as Speech-Worker

  Note over D: Speaking, 持续上行音频(AEC 已去自激)
  D->>B: Opus frames (播放中仍上行)
  B->>B: speaking && bargeinVadEnabled -> checkBargein
  B->>S: /internal/speech/vad (高阈值)
  S-->>B: voice=true
  B->>B: 连续 N 帧确认 -> handleAbort
  B-->>D: {"type":"tts","state":"stop"}
  D->>D: 停止播放 -> Listening
  B->>B: enterListening -> startVad (新一轮)
  Note over D: 用户继续说话(同一句)
  D->>B: Opus frames
  B->>S: vad/asr ... 进入正常回复
```

---

## 7. speech-worker 改动（可选增强）

### 7.1 Barge-in VAD 接口复用

现有 `/internal/speech/vad`（`speech-worker/main.py:249`）已支持任意 Opus 帧输入与 threshold 参数，**直接复用**，仅需服务端传更高 threshold。无需改 worker。

### 7.2 神经 VAD（可选，提升方案 B 鲁棒性）

RMS 能量法在嘈杂环境/AEC 残留下易误判。可选引入 silero VAD：

- 新增 `POST /internal/speech/vad/neural`：输入 Opus 帧 → 解码 PCM → silero 判定语音段。
- 服务端 barge-in 优先调神经 VAD；正常听音端点检测可继续用能量法（低延迟）或统一神经 VAD。
- 代价：增加模型加载与推理延迟（CPU int8 可接受），需评估 ESP32-S3 设备并发数。

### 7.3 流式 TTS（可选，远期）

当前 `ttsOpusFrames` 整句返回，打断只能在"句间"或"帧发送循环"生效。若改为按句流式（参考 `sendAudioHandle.sendAudioMessage` 的 `sentence_start`/`LAST` 语义），可在 LLM 流式产出时边生成边播、边播边断，进一步降低打断残音。属二期。

---

## 8. 状态机与边界条件

| 当前状态 | 事件 | 动作 | 下一状态 |
|---------|------|------|---------|
| Speaking | 收 `abort`（唤醒词/按键） | `handleAbort`：清队列、发 stop、转听 | Listening |
| Speaking + bargein | 上行帧 VAD 连续命中 | `handleAbort` → 转听 | Listening |
| Speaking | TTS 帧发完 | 发 `tts stop`、`speaking=false` | Listening（auto）/ Idle（manual） |
| Listening | VAD 端点 | `triggerReply` → ASR/chat/TTS | Speaking |
| 任意 | `listen start` | 复位 aborted、`startVad` | Listening |
| 任意 | 连接关闭 | `stopVad`、取消 pending、shutdown worker | Closed |

边界与防抖：

- **重复 abort**：`handleAbort` 用 `if (ds.aborted) return;` 幂等保护，避免多次发 stop。
- **竞态**：`speakReply.finally` 的 `startVad` 与 `handleAbort.enterListening` 都想转听，用 `speaking`/`replying` 标志 + 单线程 `ds.worker` 串行化，保证只触发一次。
- **TTS 刚开始**：`min-speaking-ms` 内忽略 barge-in，避免设备一开口就被环境音打断。
- **AEC 未开设备**：`bargeinVadEnabled=false`，仅走方案 A/C，绝不在无 AEC 时开服务端 VAD（否则必自激）。
- **打断时 LLM 仍在生成**：`chat()` 为阻塞调用，`aborted` 在 TTS 发送前检查可跳过发送；LLM mid-stream 不可中断（接受此限制，结果丢弃）。

---

## 9. 风险与对策

| 风险 | 影响 | 对策 |
|------|------|------|
| 无 AEC 设备开服务端 VAD | TTS 自激，频繁误打断 | `bargeinVadEnabled` 严格按设备 AEC 能力开启；默认关闭 |
| AEC 残留导致误判 | 偶发误打断 | 高 threshold + 连续帧确认 + `min-speaking-ms`；可选神经 VAD |
| 能量 VAD 抗噪弱 | 嘈杂环境误/漏判 | 二期引入 silero；或设备侧端点检测为主 |
| `chat()` 阻塞不可中断 | 打断后旧回复仍生成完才丢弃 | 二期流式 LLM + 可取消 future；当前接受丢弃 |
| 打断后转听竞态 | 重复 startVad / 漏 listen | 单线程 worker 串行化 + 标志去重（§8） |
| 唤醒词打断需 AFE | 非 AFE 固件说话时无法唤醒 | 文档标注：推荐 ESP32-S3 开 `CONFIG_USE_AFE_WAKE_WORD` |

---

## 10. 实施步骤与优先级

1. **P0 方案 A 联动**（最小可用）：增强 `handleAbort`（清队列 + `enterListening` 转听去重）；验证 AFE 唤醒词打断 + 按键打断端到端。**零固件改动。**
2. **P0 状态机字段**：`DeviceSession` 增 `speaking`/`bargeinVadEnabled` 等，在 `sendTtsState` 处维护。
3. **P1 方案 B（AEC 设备）**：实现 `checkBargein` + `handleBinaryMessage` 分流；按设备 profile 开启；参数可配置。
4. **P1 能力协商**：OTA/hello 上报 AEC 能力，服务端动态启停 barge-in VAD。
5. **P2 神经 VAD**：speech-worker 新增 silero VAD 接口，barge-in 优先使用。
6. **P2 流式 TTS/LLM**：按句流式发送与可中断，降低打断残音。

---

## 11. 变更清单（预估）

### backend

```
backend/src/main/java/com/jiaoyou/emotion/device/XiaozhiWebSocketHandler.java
  - DeviceSession: 新增 speaking/bargeinVadEnabled/bargeinVoiceStreak 字段
  - handleAbort: 增强（清队列 + enterListening + 幂等）
  - handleBinaryMessage: 新增 barge-in 分流
  - 新增 checkBargein / drainRecentFrames / enterListening / clearPendingTts
  - sendTtsState: 维护 speaking 标志
  - vadTick/speakReply: 与新状态机对齐去重
backend/src/main/resources/application.yml
  - device.bargein.* 参数
```

### speech-worker（可选）

```
speech-worker/main.py
  - 可选：POST /internal/speech/vad/neural（silero）
speech-worker/requirements.txt
  - 可选：silero-vad / onnxruntime
```

### esp32-main

- 方案 A/C：**无改动**（依赖既有 AFE 唤醒词 / 按键 abort）。
- 方案 B：**无协议改动**，仅需目标设备开启 AEC（`aec_mode_==kAecOn`，`kListeningModeRealtime`）；可选扩展 hello 上报 `features.aec`。

---

## 12. 验证要点

- 唤醒词打断：设备播放长句 TTS 中说唤醒词 → 立即停播 → 进入听音 → 正常回复。
- 按键打断：播放中按键 → 停播 → 听音。
- AEC 语音打断（AEC 设备）：播放中直接说话 → 停播 → 用同一句话进入回复。
- 误打断：无 AEC 设备播放中拍手/说话 → 不应被打断（barge-in 关闭）。
- 竞态：连续快速打断/恢复 → 无重复 `tts stop`、无漏 `listen start`、VAD 不重复启动。
- 边界：TTS 刚开始 `min-speaking-ms` 内 → 不响应 barge-in。

---

## 13. 实现状态（方案 A 已实施）

已按方案 A（唤醒词/按键打断，零固件改动）完成 P0 改动，编译通过。

已改动文件：

- `backend/src/main/java/com/jiaoyou/emotion/device/XiaozhiWebSocketHandler.java`

已实现内容：

- `DeviceSession` 新增 `volatile boolean speaking` 标志，等价参考方案的 `client_is_speaking`。
- `sendTtsState` 在 `start`/`stop` 时维护 `speaking`。
- `handleListen` 的 `start`/`detect` 分支复位 `speaking=false`，确保每轮听音干净起始。
- `handleAbort` 增强：
  - 接收并记录 `reason`（区分 `wake_word_detected` 与按键 `none`）。
  - 幂等保护：已在打断流程中则忽略重复 `abort`，避免重复发 `tts stop`。
  - 复位 `speaking=false`、`replying=false`，避免 `vadTick` 被卡（不再依赖后续 `listen start` 复位）。
  - 清空 `ds.frames`/`vadReadIndex`/`vadVoiceStarted`，丢弃打断期间上行残留，避免污染下一轮 ASR。
  - 仍发 `tts stop` 通知设备立即停止播放并回到 Listening。
- `handleTextMessage` 的 `abort` 分支传入 `reason`。

待真机验证（需 ESP32 开启 `CONFIG_USE_AFE_WAKE_WORD`）：

- 设备播放长句 TTS 中说唤醒词 → 立即停播 → 进入听音 → 正常回复。
- 播放中按物理键 → 停播 → 听音。
- 连续快速打断/恢复 → 无重复 `tts stop`、无漏 `listen start`。

未实施（属方案 B / 二期）：播放中 Barge-in VAD、AEC 能力协商、神经 VAD、流式 TTS。
