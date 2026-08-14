# ESP32 + 后端语音聊天功能完整技术文档与低延迟优化路线

> 版本：2026-08-14
> 范围：esp32-main 固件、backend（Java/Spring）、speech-worker（Python/FastAPI）三组件的语音聊天全链路
> 目标：快速响应、真人互动式语音聊天体验（说完即答 ≤1.5s，随时打断 ≤300ms）

---

## 1. 系统总览

### 1.1 组件与部署

| 组件 | 技术栈 | 端口/位置 | 职责 |
|---|---|---|---|
| ESP32 固件 | ESP-IDF, ESP32-S3, OTTO_ROBOT 板型 | 设备端 | 音频采集/播放、AFE(降噪+VAD)、唤醒词、Opus 编解码、WS 客户端、MCP server |
| backend | Java 17 + Spring Boot | :8080 | 设备接入(WS)、OTA、协议状态机、LLM 编排、工具调用、会话/记忆持久化 |
| speech-worker | Python 3.12 + FastAPI | :8091 | Opus 编解码、VAD(RMS)、ASR(faster-whisper)、TTS(edge-tts) |
| 基础设施 | MySQL / Redis | 3306/6379 | 会话消息持久化(MySQL)；设备 token/绑定码(Redis) |
| LLM | 智谱 GLM（open.bigmodel.cn） | 云端 | 对话生成、function calling |

当前 OTA 地址：`http://192.168.100.141:8080/xiaozhi/ota/`（sdkconfig:574），设备经 OTA 拿到 WS URL+token 后连 `/xiaozhi/v1/`。

### 1.2 端到端数据流

```
[用户说话]
   │
   ▼  I2S 采集 16kHz mono
ESP32: AFE(NS-Net降噪 + WebRTC VAD) ── 唤醒词(AFE WN: 你好小智/小龙小龙)
   │  Opus 编码 (16k/mono/60ms帧, VOIP, complexity=0)
   ▼  WebSocket 二进制帧(裸 Opus, v1协议无帧头)
backend (XiaozhiWebSocketHandler):
   │  1. 服务端 VAD：每150ms把新帧 base64 → HTTP POST /internal/speech/vad (RMS能量)
   │  2. 静默700ms判定说话结束
   │  3. 整段帧 → POST /asr/opus-frames → faster-whisper base (beam=1, CPU int8)
   │  4. 意图分类(关键词) → GLM 流式SSE → SentenceSplitter 按标点切句
   │  5. 每句 → POST /tts/opus-stream (edge-tts 流式) → NDJSON 逐帧回
   ▼  每帧 BinaryMessage 下发, Thread.sleep(60ms) 定速
ESP32: Opus 解码 → I2S 播放
   │
[设备发声]
```

---

## 2. ESP32 固件实现细节

### 2.1 构建配置（sdkconfig 实测）

- `CONFIG_IDF_TARGET="esp32s3"`，`CONFIG_BOARD_TYPE_OTTO_ROBOT=y`
- `CONFIG_USE_AFE_WAKE_WORD=y`、`CONFIG_USE_AUDIO_PROCESSOR=y`（AFE 降噪+VAD）
- `CONFIG_USE_DEVICE_AEC` 未设置（Kconfig 依赖板型列表不含 OTTO_ROBOT）→ **aec_mode_ = kAecOff**
- `CONFIG_USE_SERVER_AEC` 未设置
- 唤醒词模型：`CONFIG_SR_WN_WN9_NIHAOXIAOZHI_TTS=y` + `CONFIG_SR_WN_WN9_XIAOLONGXIAOLONG_TTS=y`（双唤醒词）
- NS：`CONFIG_SR_NSN_WEBRTC=y`；VAD：`CONFIG_SR_VADN_WEBRTC=y`
- `CONFIG_FREERTOS_HZ=100`（tick 10ms，对音频任务调度粒度偏粗）
- WiFi：`CONFIG_ESP_WIFI_STA_DISCONNECTED_PM_ENABLE=y`，`CONFIG_ESP_PHY_MAX_TX_POWER=20`

### 2.2 音频链路（main/audio/）

**采集/编码上行**（audio_service.h:26-34 注释即架构）：
```
MIC → [AFE Processor] → Encode Queue → [Opus Encoder] → Send Queue → Server
Server → Decode Queue → [Opus Decoder] → Playback Queue → Speaker
```

- Opus 帧长 `OPUS_FRAME_DURATION_MS = 60`（audio_service.h:37）
- 编码器：16000Hz/1ch，`SetComplexity(0)`（audio_service.cc:38-40，最低复杂度省 CPU）；esp-opus-encoder 用 `OPUS_APPLICATION_VOIP`，未显式设码率（默认）
- 队列深度：encode 任务队列 2、playback 任务队列 2、decode/send 包队列各 `2400/60 = 40` 帧（≈2.4s 音频）（audio_service.h:38-41）
- 三个 FreeRTOS 任务（audio_service.cc:103-136）：
  - `audio_input`：栈 6KB，优先级 8，**绑定核 1**（AFE 模式）
  - `audio_output`：栈 4KB，优先级 3
  - `opus_codec`：栈 26KB，优先级 2
- 音频电源管理：15s 无输入/输出自动关 codec 输入输出（AUDIO_POWER_TIMEOUT_MS，audio_service.h:45）

**AFE 处理器**（processors/afe_audio_processor.cc）：
- `AFE_TYPE_VC` + `AFE_MODE_HIGH_PERF`，`aec_mode=AEC_MODE_VOIP_HIGH_PERF`（但本板 aec_init=false，L55-61）
- NS-Net 神经降噪开启（L42-48），AGC 关闭（L52）
- VAD：`VAD_MODE_0`，`vad_min_noise_ms=100`（L36-37）
- AFE 任务核 1、优先级 1（L50-51），`AFE_MEMORY_ALLOC_MORE_PSRAM`
- **VAD 状态变化仅通过回调 `OnVadStateChange` 通知固件内部（L138-146），不上报服务器**——这是端点检测文档方案 A 要补的点
- `EnableDeviceAec` 在本板走 `#else ESP_LOGE("Device AEC is not supported")`（L171-183）

**唤醒词**（wake_words/afe_wake_word.cc）：AFE Wakenet 检测，命中后回调 `on_wake_word_detected`，并缓存唤醒词音频编码发给服务器（application.cc:640-647）。

### 2.3 网络协议（protocols/websocket_protocol.cc）

- 当前用 WebSocket 协议（mqtt_protocol.cc 为备选未启用）
- hello 上行：`{type:hello, version, features:{mcp:true(, aec)}, transport:websocket, audio_params:{format:opus, sample_rate:16000, channels:1, frame_duration:60}}`（L202-225）
- 握手头：`Authorization: Bearer <token>`、`Protocol-Version`、`Device-Id`、`Client-Id`（L100-109）
- 等服务器 hello 超时 10s（L188）
- 二进制帧三版本：v1 裸 Opus、v2 带 timestamp（服务端 AEC 用）、v3 简化头（type+payload_size）。**当前后端按 v1 裸 Opus 处理**（后端 handleBinaryMessage 无帧头解析）
- 断线回调 `OnDisconnected` → 关通道回 idle

### 2.4 应用状态机（application.cc）

状态：`starting/configuring/idle/connecting/listening/speaking/upgrading/activating/audio_testing`（L21-34）。

主事件循环 `MainEventLoop`（L577-620）：优先级提到 3，事件位驱动（SCHEDULE/SEND_AUDIO/WAKE_WORD/VAD_CHANGE/ERROR）。**SEND_AUDIO 事件里循环 PopPacketFromSendQueue→SendAudio 直到空**（L592-598）。

关键迁移：
- idle → 唤醒词命中：`OnWakeWordDetected`（L622）→ 编码唤醒词音频发出 → `SendWakeWordDetected` → 进 listening。因 aec off，listening mode = **kListeningModeAutoStop**（L647）
- listening：进态时 `SendStartListening` + 开 AFE + 关唤醒词（L701-711）
- 收到 `tts start` → speaking（L426-432）；speaking 时**关 AFE 处理，只留 AFE 唤醒词检测**（L713-724）
- 收到 `tts stop` → AutoStop 模式回 listening，ManualStop 模式回 idle（L433-442）
- **打断（barge-in）**：speaking 中唤醒词命中 → `AbortSpeaking(kAbortReasonWakeWordDetected)` → 发 `abort` 消息（L653-654, 660-664）。**自由语音打断不可用**（无 AEC，speaking 时 AFE 关闭，麦克风上行关闭）
- 按键：ToggleChatState/StartListening/StopListening（L245-343），speaking 中按键 = 打断

### 2.5 MCP 端侧（mcp_server.cc）

固件即 MCP server：WS 收到 `{type:mcp, payload}` → `McpServer::ParseMessage`（application.cc:467-471）。实现 initialize/tools-list/tools-call（JSON-RPC 2.0，协议版本 2024-11-05）。工具含 Otto 机器人运动控制、音量、亮度等通用设备工具；执行在独立线程（esp_pthread），运动类 fire-and-forget。

### 2.6 固件侧延迟相关事实

| 项 | 现状 | 影响 |
|---|---|---|
| Opus 帧长 | 60ms | 单帧打包延迟即 60ms（20ms 帧可降但增协议开销） |
| Opus 复杂度 | 0 | 编码 CPU 占用最低，OK |
| AFE 处理 | NS+VAD，核1 | fetch_with_delay 阻塞取帧，正常 |
| FreeRTOS tick | 100Hz (10ms) | 任务唤醒粒度 10ms，轻微 |
| WiFi 省电 | 音频通道打开时 `SetPowerSaveMode(false)`（application.cc:407） | 已规避 listen 模式 PS 抖动 |
| speaking 时上行 | 关闭（仅唤醒词） | 无法自由语音打断 |
| 音频通道 | 按需打开，idle 时关闭 | 每次对话首轮有 WS 重连+hello 开销（TCP+WS握手+hello 往返） |

---

## 3. Java 后端实现细节

### 3.1 接入层

- WS 端点：`/xiaozhi/v1/` → `XiaozhiWebSocketHandler`（1266 行，核心）；`/ws/v1/devices` 为 mock 桩（WebSocketConfig.java:22-25）
- 握手取 `Device-Id/Client-Id/Authorization`，token 查 Redis（key `device:token:<uuid>`，TTL 6400s）；**token 为空直接放行，校验失败仅标记 bound=false，连接仍建立**（DeviceBindingService.java:88-95）——安全风险
- session 包装 `ConcurrentWebSocketSessionDecorator(5s 发送超时, 2MB 缓冲)`
- 上行消息：`hello / listen(start|detect|stop) / abort / mcp`；下行：`hello / stt / tts(start|sentence_start|stop) / mcp`
- 二进制帧：裸 Opus 直接 append 到 `ds.frames`（ArrayList，上限 800 帧≈48s，溢出静默丢弃）

### 3.2 与 speech-worker 交互（SpeechWorkerClient，全部 HTTP REST）

| 调用 | 端点 | 形态 | 超时 |
|---|---|---|---|
| VAD | POST /internal/speech/vad | JSON+base64 帧，**每 150ms 一次** | connect 3s / read 5s（独立 RestTemplate） |
| ASR | POST /internal/speech/asr/opus-frames | 整段帧，非流式 | 60s |
| TTS 整段 | POST /internal/speech/tts/opus-frames | 文本→全部帧 | 60s |
| TTS 流式 | POST /internal/speech/tts/opus-stream | NDJSON 逐帧 | 60s |

- RestTemplate 用 `SimpleClientHttpRequestFactory`，**无连接池，每次新建 TCP**
- VAD 挂掉降级：Opus 包 ≥18 字节算有人声

### 3.3 对话管线（一次说话全过程）

1. `listen start` → 启动 vadTick：每 150ms（vadPollMs）把新到帧发 worker VAD，连续有声 tick≥2 确认开始，静默 700ms（vadSilenceMs）判结束；VAD 空闲 30s 关连接进 standby
2. 结束 → 帧快照 → `asrOpusFrames`（整段）→ 发 `stt{text}`
3. `SafetyService.isHighRisk` 关键词拦截
4. `ChatService.classifyIntent`：**纯关键词匹配** TASK/CHAT（ChatService.java:369-384）
5. LLM（ZhipuLlmGateway）：
   - TASK→GLM-4 (temp 0.3)，CHAT→GLM-4.7-Flash (temp 0.8)，摘要/记忆→Flash (temp 0.1)；超时 80s
   - `streamChat` SSE 流式；有 tool_calls 时抑制 onDelta（防半句 TTS），失败降级 defaultModel；工具循环 maxRounds=3
   - prompt = 双 system（人设"小晴"+工具指令）+ 会话摘要（TASK 200/CHAT 400 字）+ 长期记忆画像（800/1000 字）+ 历史（TASK 1 条 / CHAT 6 条，token 预算 1500）+ 动态 systemHint + user
6. 流式 delta → `SentenceSplitter`（。！？；…\n 切句）→ 每句 `tts start`/`sentence_start` → worker `/tts/opus-stream` NDJSON 逐帧 → 每帧下发 ESP32，**帧间 Thread.sleep(60ms) 定速**（XiaozhiWebSocketHandler L1075）
7. 全部结束 `tts stop`；AI 回复 @Async 落库 MySQL

### 3.4 MCP 工具调用

- 设备 hello 带 `features.mcp=true` → 发 initialize(id=1)+tools/list(id=2，支持分页)
- LLM 工具表 = 服务端 6 个（提醒/留言类）+ **仅 TASK 意图时**挂设备 MCP 工具
- 调用：WS 发 `tools/call`（id≥100），`CompletableFuture.get(15s)` 阻塞等结果，异常回灌 LLM

### 3.5 会话与记忆

- 全部 MySQL：`chat_session`（memorySummary + summarizedMessageCount）+ `chat_message`；AI 回复异步写
- 设备会话按 user+device+ACTIVE 复用，跨 WS 重连续聊
- 每 5 条增量摘要（@Async）；摘要后异步提取长期记忆（UserMemoryService，同步锁防并发）
- Redis 仅用于绑定码/WS token

### 3.6 后端延迟热点（实测与代码双重确认）

| # | 热点 | 量级 |
|---|---|---|
| H1 | ASR 整段非流式：静默 700ms 判结束后才开始 ASR，whisper base CPU int8 beam=1 | 1~2s |
| H2 | VAD 远程化：每 150ms 同步 HTTP 调 worker，VAD 调度池仅 2 线程，多设备互堵 | 每 tick 10~50ms+，且扩展性差 |
| H3 | LLM 首 token：prompt 大（26 工具+长记忆时） | 0.8~2s+ |
| H4 | TTS edge-tts 云端往返 | 首帧 0.3~0.8s |
| H5 | TTS 定速下发 sleep(60ms)，无设备播放进度反馈 | 缓冲策略僵化 |
| H6 | 无 HTTP 连接池，VAD 热路径 base64 编解码 | 每次 +TCP 握手 |
| H7 | MCP 工具调用串行阻塞 15s 上限 | 工具轮卡顿 |
| H8 | 每设备单线程 executor 串行 ASR→LLM→TTS | 同设备并发=1（可接受） |

文档实测基线：优化前首字延迟 5~12s；P0/P1（bargeinGrace 300ms、poll 150ms、silence 700ms、GLM 流式+按句 TTS）后**首句约 2s**（docs/esp32-latency-optimization-plan.md）。

---

## 4. speech-worker 实现细节

- FastAPI + uvicorn，:8091，lifespan 预热模型，`HF_HUB_OFFLINE=1` 离线加载（main.py:26,78-90）
- **ASR**：faster-whisper base，CTranslate2，CPU int8（main.py:178-179）。设备路径 `beam_size=1`（贪心，约快 2x），`vad_filter=True`，`condition_on_previous_text=False`（防幻觉）。包在 `asyncio.to_thread` 里避免阻塞事件循环（main.py:341,375）
- **静音门控**：opus 解码后 max_rms < 100 直接跳过 ASR（main.py:358-374, opus_codec.py:17-45）
- **VAD**：无神经模型，纯 RMS 能量（main.py:294-316），threshold 由调用方传（默认 250）
- **TTS**：edge-tts（微软在线，zh-CN-XiaoxiaoNeural）；流式接口 `/tts/opus-stream`：edge-tts stream → ffmpeg 管道实时转 PCM → opuslib 逐帧编码 → NDJSON 吐出，记录首帧延迟（main.py:487-556）。兜底：macOS say / 提示音
- **Opus 参数**：16k/mono/60ms/960 samples/16bit，APPLICATION_AUDIO（opus_codec.py:12-73），与固件完全对齐
- 接口清单：health / vad / asr(文件) / asr/opus-frames / voice/save-opus / tts / tts/opus-frames / tts/opus-stream / files

---

## 5. 当前延迟预算拆解（用户说完话 → 设备开始出声）

| 阶段 | 耗时估算 | 说明 |
|---|---|---|
| ① 端点检测（静默判定） | 700ms | vadSilenceMs 固有等待 |
| ② ASR（整段 whisper base, CPU） | 800~2000ms | 句长相关，beam=1 |
| ③ 意图+prompt 组装+安全检查 | 20~50ms | 关键词匹配，本地 |
| ④ LLM 首句（智谱 SSE 到第一个完整句） | 600~1500ms | prompt 大小敏感 |
| ⑤ TTS 首帧（edge-tts 云端 + ffmpeg + opus） | 300~800ms | 网络敏感 |
| ⑥ 下发+设备解码播放起播 | 100~250ms | WS + 60ms 帧 + 缓冲 |
| **合计（典型）** | **2.5~5.3s** | 优化后实测首句 ~2s（好情况） |

打断延迟：唤醒词打断 → abort → 后端 epoch 取消 ≈ 300~500ms（bargeinGraceMs=300）；自由语音打断不支持。

---

## 6. 优化改进技术路线（目标：真人互动式）

目标体验指标：
- 用户说完 → 设备开口：**≤1.5s**（理想 ≤1.0s）
- 任意时刻语音打断 → 停止播报：**≤300ms**
- 打断后新回答首响：**≤1.5s**
- 支持边说边听（全双工感）、思考填充音、情绪一致的多轮

### P0 — 低成本快赢（1~2 天，预期 2.5s → 1.6~1.8s）

1. **VAD 本地化（去 HTTP 轮询）**：后端引入轻量 VAD 直接算——Opus 帧可在 Java 侧用 opus-java 解码算 RMS，或更好：把 150ms 轮询改为 speech-worker 常驻 WebSocket 推送。至少做到：VAD 调用走连接池（OkHttp/Apache HttpClient 替换 SimpleClientHttpRequestFactory）+ VAD 调度池从 2 提到 8+。省 H2/H6。
2. **WS 通道保活**：固件 idle 不断开 WS（或退化为心跳保活），消除每轮对话 TCP+WS+hello 重建开销（100~400ms）。配套后端去掉"VAD 空闲 30s 关连接"或延长到 5min。
3. **TTS 下发节奏自适应**：sleep(60ms) 改为"追赶式"——记录设备已收帧时长 vs 已播放时长（设备可在 tts stop 后回 ack，或按发送时刻估算），保持设备端 200~400ms 缓冲即可，避免慢产快发/快产慢发失配。
4. **LLM prompt 瘦身**：CHAT 意图历史 6→4 条、画像 1000→600 字；TASK 意图不注入画像；工具 schema 描述压缩。降首 token 200~500ms。
5. **静音参数微调**：vadSilenceMs 700→500ms（配合 voice-confirm-ticks=2 已有防抖，句中停顿容忍仍够）；listen.detect 后 greeting 与 VAD 并行。

### P1 — 结构升级（1~2 周，预期 → 1.0~1.3s + 自由打断）

6. **设备端 VAD 上报（端点检测方案 A）**：固件在 `on_vad_change` 回调里发 `{type:"vad", state:"start|stop"}`（listening 中才发，2-3 帧防抖）。后端以设备 VADNET 神经 VAD 为权威端点源，废除 150ms HTTP 轮询与 vadTick 能量判定，端点等待从 700ms 降到 **200~300ms**（VADNET 尾音判定本身）。这是端侧最值钱的一个改动。
7. **自由语音打断（barge-in 方案 B）**：
   - 板型允许的话开 `CONFIG_USE_DEVICE_AEC`（需有参考通道的 codec；Otto 当前 no_audio_codec 无双通道则走不通，需硬件确认）
   - 退路：speaking 期间保持 AFE 处理开启（不 EnableVoiceProcessing(false)），持续上行音频，后端高阈值(600)+连续 3 帧确认+min-speaking-ms 800 防误触。无 AEC 时阈值要更高且可能自激，实测调参
   - 协议层：上行音频在 speaking 状态不再被固件丢弃（application.cc:401-405 现在只在 speaking 收下行）
8. **流式 ASR**：speech-worker 引入流式模型——中文首选 **SenseVoice-Small**（非流式但 10s 音频 ~70ms，整段也快一个数量级）或 **Paraformer-streaming**（真流式，边说边转）。配合⑥的设备 VAD start/stop，可实现"边说边识别，说完即出文本"，②从 800~2000ms → **100~300ms**。whisper base 留作 fallback。
9. **ASR 投机执行**：设备 VAD stop 前若已有高置信部分转写，LLM 预生成开场（"嗯嗯/我想想"类填充或基于上半句的预答），stop 确认后修正继续。进一步压缩感知延迟。
10. **TTS 本地化/近地化**：edge-tts 是云端微软服务，首帧 300~800ms 且受网络波动。选项：
    - 本地轻量 TTS（如 piper-zh / Matcha-TTS / GPT-SoVITS 精简）首帧可 <150ms
    - 或保留 edge-tts 但加**常用语料缓存**（greeting、确认语、追问语 opus 帧缓存，命中即 0ms）
11. **GPU/更优 ASR 部署**：若有 GPU，faster-whisper small/medium 或 SenseVoice GPU，ASR 再降；无 GPU 则 SenseVoice CPU 已够。

### P2 — 体验拟真（2~4 周）

12. **思考填充音**：LLM 首 token >800ms 时先播预缓存的"嗯…/让我想想"（情感匹配），真人对话中填补沉默的关键手段。
13. **情绪语音**：LLM 输出带 emotion 标签（协议已有 `llm{emotion}` 下行驱动表情），TTS 按情绪切换 edge-tts style/音色参数，或本地 TTS 条件生成。
14. **全双工 listen 模式**：aec 可用时固件用 kListeningModeRealtime（代码已支持，application.cc:273），说完不等待、随时插话。
15. **打断后上下文衔接**：abort 时已播句与未播句区分落库，下一轮 prompt 注入"（刚才说到一半被打断：…）"，让 LLM 自然接续而非重播。
16. **多设备并发治理**：VAD 池/HTTP 池/@Async 池全部显式配置（当前 @Async 是 SimpleAsyncTaskExecutor 无界，量大有风险）；MCP 工具调用从设备 worker 线程剥离到独立池。
17. **传输层评估**：局域网场景 WS 足够；若走向公网/弱网，评估 mqtt+udp 方案（docs/mqtt-udp.md 已有完整设计，UDP+AES-CTR，抗抖动更好），或至少升级到二进制协议 v3 带序列号支持乱序检测。

### P3 — 安全与工程化（并行）

18. WS token 空校验放行漏洞修复（DeviceBindingService.java:89-91）；application.yml 硬编码密钥迁移到环境变量。
19. speech-worker README 补齐 8 个接口与环境变量（现严重滞后）。
20. 端到端延迟可观测：固件/后端/worker 三侧打 t0~t6 时间戳（说完/ASR完/首token/首TTS帧/首播放），日志汇聚成延迟直方图，优化用数据说话。

### 延迟目标演进表

| 阶段 | 端点等待 | ASR | LLM首句 | TTS首帧 | 合计(说完→出声) | 打断 |
|---|---|---|---|---|---|---|
| 现状 | 700ms | 0.8~2s | 0.6~1.5s | 0.3~0.8s | 2.5~5.3s | 仅唤醒词 ~400ms |
| P0 | 500ms | 0.8~2s | 0.4~1.2s | 0.3~0.8s | 1.6~1.8s | 同左 |
| P1 | 200~300ms | 0.1~0.3s | 0.4~1.0s | 0.15~0.4s | **1.0~1.3s** | 自由语音 ≤300ms |
| P2 | 同左+填充音掩盖 | 投机预生成 | 同左 | 缓存命中≈0 | **感知 ≤1.0s** | 全双工 |

### 风险与依赖

- Otto 板无 codec 参考通道 → 设备端 AEC 可能硬件不可行，barge-in 退路方案（高阈值+上行常开）需实测误打断率
- SenseVoice/Paraformer 引入需验证 CPU 推理耗时与内存（worker 当前纯 CPU）
- 本地 TTS 音色质量 vs edge-tts 需主观评测，建议缓存策略先行（零风险）
- 固件改动（VAD 上报、speaking 上行常开）需 OTA 全量验证，注意 60ms 帧下 WS 上行带宽 ≈ 3~5KB/s，无压力

---

## 附录 A：关键文件索引

| 层 | 文件 | 要点 |
|---|---|---|
| 固件 | main/application.cc | 状态机 L577-731，打断 L653-664 |
| 固件 | main/audio/audio_service.cc/.h | Opus 参数 L37-41，任务 L103-136，队列 L38-41 |
| 固件 | main/audio/processors/afe_audio_processor.cc | AFE/NS/VAD 配置 L30-61，VAD 回调 L138-146 |
| 固件 | main/protocols/websocket_protocol.cc | hello L202-225，二进制 v1/v2/v3 L28-58 |
| 固件 | main/mcp_server.cc | MCP server |
| 后端 | device/XiaozhiWebSocketHandler.java | 全链路编排，VAD tick/ASR/LLM/TTS/abort/MCP |
| 后端 | speech/SpeechWorkerClient.java | worker HTTP 客户端 |
| 后端 | llm/ZhipuLlmGateway.java | GLM 流式/工具循环/模型分流 |
| 后端 | chat/ChatService.java | 意图分类/上下文组装/摘要 |
| worker | speech-worker/main.py | 8 个接口，whisper/edge-tts 管线 |
| worker | speech-worker/opus_codec.py | Opus 参数基准 |
| 文档 | docs/esp32-latency-optimization-plan.md | 已完成的 P0/P1 延迟优化记录 |
| 文档 | docs/esp32-barge-in-interrupt-plan.md | 打断三方案，方案 A 已落地 |
| 文档 | docs/listening-endpoint-detection-plan.md | 设备 VAD 上报方案（P1-⑥ 的依据） |
| 文档 | docs/websocket.md / mqtt-udp.md | 协议规范 / 备选传输 |
