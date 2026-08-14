# 语音聆听端点检测（动态聆听）实现方案

> 目标：让机器人「只要客户还在说话就一直在听」，当客户停止说话、静默 1 秒后再开始回答；
> 不使用固定聆听时长硬截断，也不靠把固定时长调得很大来「拖延」。

> **实现状态**：方案 B 已落地（2026-07-14）。后端 VAD 由 Opus 包大小近似改为 speech-worker 真实 RMS；新增自适应噪声地板；移除 `device.vad.max-listen-ms` 强制截断；`silence-ms` 调整为 1000ms。详见第 5.3 节。

---

## 1. 背景与目标

### 1.1 用户诉求

- 客户在说话期间，机器人应持续处于聆听状态，不要打断。
- 客户停止说话（没声音）**1 秒后**，机器人再开始回答。
- **不要固定聆听时长**：固定时长偏短时，客户还没说完就开始回答；
  固定时长偏长时，又会无谓等待，体验差。
- 本质：聆听结束的判定应由「语音活动状态」驱动，而不是由「计时器」驱动。

### 1.2 设计原则

- 端点检测以 **VAD（语音活动检测）** 为唯一触发源，静默达到阈值即回答。
- 消除「固定最大聆听时长强制截断」这一机制。
- 保留一个**极长安全兜底**（仅防失语/无限聆听，不作为正常端点）。
- 复用现有架构：设备 AFE 已有神经网络 VAD，后端 `XiaozhiWebSocketHandler`
  已有 VAD 轮询框架，speech-worker 已有 RMS VAD 接口。

---

## 2. 现状链路分析

### 2.1 整体数据流

```
ESP32 麦克风 ──> AFE(降噪NS + 神经VAD) ──> Opus编码 ──WebSocket二进制帧──> 后端
                                                                          │
                                            后端 vadTick(每300ms) <──────┘
                                                  │
                            判定「说话→静默1s」或「达到最大聆听时长」
                                                  │
                                          triggerReply() ──> ASR ──> LLM ──> TTS ──> 设备播放
```

### 2.2 设备端（ESP32）现状

文件：`esp32-main/main/audio/processors/afe_audio_processor.cc`、`audio/audio_service.cc`、`application.cc`

- AFE 配置 `vad_init = true`（当 `CONFIG_USE_DEVICE_AEC` 未定义时），使用 **VADNET 神经网络 VAD**
  （`ESP_VADN_PREFIX` 模型），`vad_mode = VAD_MODE_0`，`vad_min_noise_ms = 100`。
- AFE 在 `AudioProcessorTask()` 中对每个 fetch 块输出 `res->vad_state`
  （`VAD_SPEECH` / `VAD_SILENCE`），并通过 `OnVadStateChange(bool speaking)` 回调上报。
- 该回调目前只做了两件事：
  - 更新 `AudioService::voice_detected_`；
  - 触发 `application.cc` 的 `MAIN_EVENT_VAD_CHANGE` → **仅刷新 LED 状态**。
- **关键问题：设备侧精确的 VAD 状态并没有上报给后端**，后端无法感知。

### 2.3 后端（Java）现状

文件：`backend/.../device/XiaozhiWebSocketHandler.java`

VAD 相关配置（均可在 `application.yml` 覆盖）：

| 参数 | 默认 | 含义 |
|------|------|------|
| `device.vad.silence-ms` | 1000 | 检测到说话后，静默多少毫秒即判定结束并回答 |
| `device.vad.threshold` | 250 | RMS 阈值（当前未真正用于判定） |
| `device.vad.poll-ms` | 300 | VAD 轮询周期 |
| `device.vad.grace-ms` | 1000 | 唤醒后宽限期，避免把唤醒词回声当作说话 |
| `device.vad.bargein-grace-ms` | 300 | 打断后宽限期 |
| `device.vad.voice-confirm-ticks` | 2 | 连续多少个 tick 检测到声音才确认「开始说话」 |
| `device.vad.max-listen-ms` | 12000 | **从开始说话计时，超过即强制回答（硬截断）** |
| `device.vad.idle-timeout-ms` | 30000 | 自始至终没检测到声音，多久后关闭会话进入待机 |
| `device.vad.packet-size-threshold` | 18 | 用 Opus 包字节数 ≥ 18 近似判定「有声音」 |

`vadTick()` 核心逻辑（约第 635–700 行）：

1. 每 `poll-ms` 取出新增 Opus 帧；
2. 用 **Opus 包大小** 近似判断是否有声音：`voice = maxFrameSize >= packetSizeThreshold`；
3. 连续 `voice-confirm-ticks` 个 tick 有声音 → 标记 `vadVoiceStarted`；
4. 若已开始说话，连续静默 ≥ `silence-ms` → `triggerReply()`；
5. **若已开始说话且 `now - vadListenStart >= max-listen-ms` → 强制 `triggerReply()`**；
6. 若始终没说话且超过 `idle-timeout-ms` → 关闭会话进入待机。

### 2.4 speech-worker 现状

文件：`speech-worker/main.py`

- 已有 `/internal/speech/vad` 接口：解码 Opus 帧 → 计算 RMS → 返回 `voice`、`maxRms`。
- 已有 `/internal/speech/asr/opus-frames` 与 `ASR_SILENCE_RMS`（静音丢弃）。
- 即：后端完全有能力拿到「真实 RMS 能量」，但当前并未调用，而是用 Opus 包大小近似。

---

## 3. 问题根因定位

### 3.1 根因一：固定最大聆听时长强制截断（`max-listen-ms`）

`vadTick()` 中：

```java
long listenElapsed = now - ds.vadListenStart;
if (ds.vadVoiceStarted) {
  if (listenElapsed >= vadMaxListenMs) {        // ← 硬截断
    log.info("xiaozhi_vad_timeout_force_end ...");
    triggerReply(ds);
  }
}
```

默认 12 秒。客户若说较长的话（>12s），即便仍在说话，也会被**强制截断回答** →
「客户还没说完，就开始回答了」。这正是用户描述的核心痛点。

### 3.2 根因二：端点判定不准确（包大小近似 VAD）

后端用 `maxFrameSize >= 18` 近似是否有声音，存在两类误判：

- **假「静默」（误截断）**：说话中自然停顿、换气、轻声词，Opus 包变小 →
  被判为静默 → 1 秒后误触发回答（句中停顿被当成句末）。
- **假「有声」（误延长）**：环境噪声/回声使包偏大 → 一直「有声」→
  靠 `max-listen-ms` 兜底截断 → 又回到根因一。

两个根因互相叠加：因为端点判不准，才需要 `max-listen-ms` 兜底；
而 `max-listen-ms` 本身又造成硬截断。**真正要修的是端点判定的准确性，
而不是调整 `max-listen-ms` 的数值。**

### 3.3 用户「不要固定很长的聆听时间」的含义

把 `max-listen-ms` 调到很大（如 60s）并不能解决问题：
- 误截断（句中停顿）依然发生，只是截断点从 12s 变成更晚；
- 正常短句也会被拖到很久才回答（因为假「有声」持续刷新）。
所以方向必须是：**用准确的 VAD 驱动端点，移除固定时长强制**。

---

## 4. 实现方案对比

### 方案 A：设备端 VAD 上报（推荐）

设备 AFE 已有精确神经网络 VAD，把 `speaking` 状态变化通过 WebSocket 文本消息
`{"type":"vad","state":"start|stop"}` 上报给后端。后端以该信号为权威端点来源。

- 优点：VAD 在降噪后干净 PCM 上判定，最准；事件驱动，延迟低（无需 300ms 轮询）；
  几乎不动后端判定框架。
- 代价：需改 ESP32 固件（发送 vad 消息）+ 后端（处理 vad 消息）。
- 适用：当前 `CONFIG_USE_AFE_WAKE_WORD=y`，AFE VAD 已启用，改造成本低。

### 方案 B：后端 RMS 能量 VAD（复用 speech-worker，无需固件）

后端每批帧调用 speech-worker `/internal/speech/vad` 拿真实 RMS，替代包大小近似；
配合自适应噪声地板 + 句中停顿容忍。

- 优点：不动固件，纯后端可上线；后端可调阈值。
- 代价：每批多一次 Opus 解码 + HTTP 调用，增加 CPU 与延迟；
  RMS 仍不如神经 VAD 抗噪（无 NS），句中停顿需靠静默窗口与最小发言时长兜。

### 方案 C：后端引入 Silero 神经 VAD

后端解码 Opus 后跑 Silero VAD（神经网络，对句中停顿鲁棒）。

- 优点：后端侧最高准确率。
- 代价：新增模型依赖与推理 CPU；延迟增加；与设备 AFE VAD 能力重复。

### 推荐

**主方案 A（设备端 VAD 上报）**，把后端从「轮询 + 包大小近似」改为
「事件驱动 + 权威端点」；同时移除 `max-listen-ms` 强制截断。
若短期内不便发版固件，可先用 **方案 B 作为过渡**（仅后端上线），
待固件就绪再切到方案 A。

---

## 5. 推荐方案详细设计（方案 A）

### 5.1 设备端改动（ESP32）

**(a) 上报 VAD 状态变化**

在 `application.cc` 的 `on_vad_change` 回调里，当处于 `kDeviceStateListening`
时，向协议层发送 vad 文本消息（带防抖，避免状态抖动刷屏）：

```cpp
callbacks.on_vad_change = [this](bool speaking) {
    // 既有：刷新 LED
    xEventGroupSetBits(event_group_, MAIN_EVENT_VAD_CHANGE);
    // 新增：仅聆听中上报
    if (device_state_ == kDeviceStateListening) {
        protocol_->SendVadState(speaking);  // 新增协议方法
    }
};
```

防抖：AFE 已有 `vad_min_noise_ms` 等迟滞；上层可再加最短持续 2~3 帧（约 120~180ms）
再上报 `stop`，避免极短抖动。

**(b) 协议层新增方法**

`protocol.h` / `websocket_protocol.cc` 新增：

```cpp
void SendVadState(bool speaking) {
    // 发送 {"type":"vad","state":"start"} 或 {"type":"vad","state":"stop"}
}
```

仅 `kListeningModeAutoStop` / `kListeningModeRealtime` 聆听阶段发送；
`kDeviceStateSpeaking` 期间不发（由 barge-in 方案单独处理）。

### 5.2 后端改动（`XiaozhiWebSocketHandler`）

**(a) 处理新的 `vad` 消息**

`handleTextMessage` 增加：

```java
if ("vad".equals(type)) {
    handleVad(ds, stringValue(json.get("state")));
    return;
}
```

**(b) `DeviceSession` 增加权威 VAD 状态字段**

```java
private volatile boolean vadDeviceSpeaking = false; // 设备权威 VAD：正在说话
private volatile long vadLastDeviceVoiceTime = 0L;  // 最近一次「正在说话」时刻
```

**(c) `handleVad`：以设备信号刷新端点计时**

```java
private void handleVad(DeviceSession ds, String state) {
  synchronized (ds) {
    if (!ds.vadActive || ds.replying || ds.speaking) return;
    long now = System.currentTimeMillis();
    if ("start".equals(state)) {
      ds.vadDeviceSpeaking = true;
      ds.vadLastDeviceVoiceTime = now;     // 有声音 → 刷新，静默窗口清零
      ds.vadVoiceStarted = true;           // 标记本轮已有发言（用于 idle 判定）
    } else { // "stop"
      ds.vadDeviceSpeaking = false;
      // 不在此处立即回答；交由 vadTick 的静默窗口判定，统一入口
    }
  }
}
```

**(d) 重写 `vadTick` 为「静默窗口」驱动**

核心思想：**只要设备还在说（`vadDeviceSpeaking=true` 或 `now - vadLastDeviceVoiceTime < silenceMs`）就继续听**；
静默达到 `silenceMs` 才回答；移除 `max-listen-ms` 强制截断。

```java
private void vadTick(DeviceSession ds) {
  long now = System.currentTimeMillis();
  synchronized (ds) {
    if (!ds.vadActive || ds.replying || ds.speaking || !ds.session.isOpen()) return;
    if (now < ds.vadGraceUntil) return; // 唤醒宽限期内不判定

    long sinceVoice = now - ds.vadLastDeviceVoiceTime;

    if (ds.vadVoiceStarted) {
      // 本轮已有人声：静默达 silence-ms 即回答
      if (sinceVoice >= vadSilenceMs) {
        log.info("xiaozhi_vad_end_of_speech sid={} silenceMs={}", ds.sessionId, sinceVoice);
        triggerReply(ds);
        return;
      }
      // （可选）极长安全兜底：仅防 VAD 失灵导致的无限聆听，不作为正常端点
      // if (now - ds.vadListenStart >= vadSafetyCapMs) { triggerReply(ds); return; }
    } else {
      // 本轮还没人声：超过 idle-timeout 关会话待机
      if (now - ds.vadListenStart >= vadIdleTimeoutMs) {
        ds.vadActive = false;
        cancelVadFuture(ds);
        sendStt(ds, "");
        // closeSession(ds); // 保持原有待机逻辑
        // ... closeForStandby = true;
      }
    }
  }
}
```

**(e) 参数调整**

- 移除/弱化 `device.vad.max-listen-ms` 的强制截断分支；
  若保留，仅作 `vadSafetyCapMs`（建议 60000ms 以上，纯兜底，且仅在
  `vadDeviceSpeaking` 仍为 true 的异常情形触发）。
- `device.vad.silence-ms` 保持 1000（即用户要求的「静默 1 秒回答」）。
- `device.vad.poll-ms` 可保留 300（仅做静默窗口超时轮询），或缩短为 150ms
  使静默结束响应更快（端点判定本身已由设备事件驱动）。
- `voice-confirm-ticks` / `packet-size-threshold` 在方案 A 下可弃用
  （端点不再依赖包大小近似）。

### 5.3 过渡方案 B（仅后端，无固件）

在固件未发版前，先把后端 VAD 从「包大小近似」切到「RMS 能量」：

- `vadTick` 每 `poll-ms` 将新增 Opus 帧批量调用 speech-worker
  `/internal/speech/vad`（返回 `voice` + `maxRms`）。
- 用 `voice` 替代 `maxFrameSize >= threshold`；
- 增加自适应噪声地板：以最近 N 帧静默段 RMS 的 P90 作噪声基线，
  阈值 = max(固定阈值, 噪声基线 × 倍数)。
- 移除 `max-listen-ms` 强制截断，逻辑同 5.2(d)。
- 缺点：每批多一次解码 + HTTP；句中停顿鲁棒性仍弱于神经 VAD。

---

## 6. 句中停顿处理（关键体验点）

「静默 1 秒」最大的风险是把**句中换气/停顿**误判成句末。缓解措施：

- **静默窗口** 1000ms 已是较强过滤（普通换气 < 600ms）。
- **最小发言时长**：可选，`vadVoiceStarted` 后要求至少发声 ≥ 300ms 才允许回答，
  避免把单个噪声当一句话。
- **设备神经 VAD**（方案 A）天然对短停顿鲁棒，是最优解。
- 若发现仍误截断，可把 `silence-ms` 调到 1200~1500，用延迟换准确率
  （但用户明确要求 1 秒，故优先靠 VAD 准确性而非加长窗口）。

---

## 7. 风险与取舍

| 风险 | 说明 | 应对 |
|------|------|------|
| 固件不发版 | 方案 A 依赖固件上报 vad | 先用方案 B 过渡，固件就绪后切换 |
| 设备 VAD 抖动 | AFE 偶发误判 | 上层 2~3 帧防抖；AFE 已有 `vad_min_noise_ms` 迟滞 |
| 无限聆听 | VAD 失灵导致一直「有声」 | 保留极长 `vadSafetyCapMs`（60s+）兜底 |
| 环境噪声大 | RMS 方案易误判 | 优先方案 A（设备 NS 已降噪）；方案 B 用自适应噪声地板 |
| 连续长语音 | 超长独白 | 60s 兜底回答一次再继续，避免单次 ASR 过长 |

---

## 8. 实施步骤

1. **后端（过渡）**：把 `vadTick` 的包大小近似换成 RMS（调用 speech-worker
   `/internal/speech/vad`）；移除 `max-listen-ms` 强制截断；接入 `vad` 消息处理
   （设备没发时自动降级为 RMS）。
2. **设备**：新增 `SendVadState`，聆听中上报 `start/stop`，带防抖。
3. **切换**：设备上线后，后端以设备 VAD 为权威端点，RMS 仅作降级。
4. **调参**：以真实对话验证 `silence-ms=1000` 体验；按需调防抖帧数与安全兜底。
5. **验证**：长短句、换气停顿、背景噪声、长时间独白四类场景回归。

---

## 9. 涉及文件清单

- 后端：`backend/src/main/java/com/jiaoyou/emotion/device/XiaozhiWebSocketHandler.java`
  （`handleTextMessage` / `vadTick` / `startVad` / `DeviceSession` / 配置注入）
- speech-worker：`speech-worker/main.py`（`/internal/speech/vad`，方案 B 使用）
- 设备：`esp32-main/main/application.cc`、`application.h`、
  `protocols/protocol.h`、`protocols/websocket_protocol.cc`、`audio/audio_service.cc`
- 配置：`application.yml`（`device.vad.*`）
