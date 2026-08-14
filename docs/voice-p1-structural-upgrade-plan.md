# P1 语音链路结构升级开发方案（1~2 周）

> 目标：说完→出声 ≤1.0~1.3s；支持自由语音打断（≤300ms 停播）
> 关联：voice-chat-full-analysis-and-optimization.md 第 6 节 P1；listening-endpoint-detection-plan.md 方案 A；esp32-barge-in-interrupt-plan.md 方案 B
> 前置：P0 已完成（延迟打点、连接池、保活已就位）
> 灰度原则：每个特性独立开关，默认关闭，逐项实测开启

---

## Task 1：设备端 VAD 上报（端点检测方案 A）★ 最值钱改动

**收益**：端点等待 500~700ms → 200~300ms（设备 VADNET 神经 VAD 尾音判定），并废除后端 150ms HTTP 轮询。

### 1.1 固件改动

**文件**：
- `esp32-main/main/protocols/protocol.h / protocol.cc`
- `esp32-main/main/protocols/websocket_protocol.cc`（仿 SendWakeWordDetected）
- `esp32-main/main/application.cc`（L364-366 回调注册、L604-609 VAD_CHANGE 分支）

**改动**：
1. protocol.h 加虚函数 + protocol.cc 实现：
```cpp
void Protocol::SendVadState(bool speaking) {
    cJSON* root = cJSON_CreateObject();
    cJSON_AddStringToObject(root, "type", "vad");
    cJSON_AddStringToObject(root, "state", speaking ? "start" : "stop");
    auto json_str = cJSON_PrintUnformatted(root);
    std::string message(json_str);
    cJSON_free(json_str);
    cJSON_Delete(root);
    SendText(message);
}
```
2. application.cc MainEventLoop 的 `MAIN_EVENT_VAD_CHANGE` 分支（L604-609）：
```cpp
if (bits & MAIN_EVENT_VAD_CHANGE) {
    if (device_state_ == kDeviceStateListening) {
        Board::GetInstance().GetLed()->OnStateChanged();
        bool speaking = audio_service_.IsVoiceDetected();
        // 防抖：与上次上报不同才发（AFE 自带滞回，通常直接发即可）
        if (speaking != last_reported_vad_) {
            last_reported_vad_ = speaking;
            protocol_->SendVadState(speaking);
        }
    }
}
```
   - 成员变量 `bool last_reported_vad_ = false;`（application.h）
   - 进 listening 时复位为 false 并不上报 stop（后端进 listening 自行重置）
3. speaking 状态的 VAD 上报留给 Task 2（barge-in）统一处理。

### 1.2 后端改动

**文件**：`XiaozhiWebSocketHandler.java`

**改动**：
1. `handleTextMessage` 增加 `case "vad"`：
```java
case "vad": {
    boolean speaking = "start".equals(payload.path("state").asText());
    ds.deviceVadSpeaking = speaking;
    ds.lastDeviceVadAt = System.currentTimeMillis();
    if (ds.listening) {
        if (speaking) {
            ds.voiceStarted = true;
            ds.silenceStartAt = 0;
        } else if (ds.voiceStarted) {
            ds.silenceStartAt = System.currentTimeMillis(); // 进入尾音窗口
        }
    }
    break;
}
```
2. vadTick 重构为双模（配置 `speech.vad.device-vad-enabled: true`）：
   - 设备 VAD 模式：**不再每 150ms 调 worker**。tick 只做两件事：
     a. `voiceStarted && !deviceVadSpeaking && now-silenceStartAt > endpointMs(默认 300ms 可配)` → 判结束走 ASR
     b. 兜底：`now - lastDeviceVadAt > 5000` 且从未收到过 vad 消息 → 降级回 worker VAD 模式并告警日志（老固件兼容）
   - worker VAD 模式：维持现状（Task 1 的连接池已让它不那么疼）
3. 进 listening 时重置 `voiceStarted=false, deviceVadSpeaking=false, silenceStartAt=0`。
4. 设备 VAD 模式下帧收集不变（handleBinaryMessage 照收）。

**配置**：
```yaml
speech:
  vad:
    device-vad-enabled: false   # 灰度：新固件铺开后置 true
    device-endpoint-ms: 300
```

**验证**：
- 固件日志应见 VAD start/stop JSON 发出；后端日志见 vad 消息接收
- 真机：说完到 stt 间隔应从 ~500ms+ASR 降到 ~300ms+ASR
- 老固件（未升级）连接时后端自动降级，日志有 fallback 告警，功能不挂

---

## Task 2：自由语音打断（barge-in 方案 B，无 AEC 退路版）

**背景**：Otto 板 no_audio_codec 无参考通道，`CONFIG_USE_DEVICE_AEC` 依赖板型不含 OTTO_ROBOT → 设备端 AEC 不可行。采用"speaking 期间上行常开 + 服务端高阈值确认"方案。唤醒词打断保持可用作兜底。

### 2.1 固件改动

**文件**：`esp32-main/main/application.cc`

**改动**：`SetDeviceState` 的 `kDeviceStateSpeaking` 分支（L713-726）：
```cpp
case kDeviceStateSpeaking:
    display->SetStatus(Lang::Strings::SPEAKING);
#if CONFIG_BARGE_IN_UPSTREAM   // Kconfig 新增开关，默认 y
    // 保持语音处理运行，持续上行，供服务端打断检测
    if (!audio_service_.IsAudioProcessorRunning()) {
        audio_service_.EnableVoiceProcessing(true);
    }
    audio_service_.EnableWakeWordDetection(true);   // AFE 唤醒词打断兜底保留
#else
    // 原逻辑：非 realtime 关上行
    if (listening_mode_ != kListeningModeRealtime) {
        audio_service_.EnableVoiceProcessing(false);
        audio_service_.EnableWakeWordDetection(true);
    }
#endif
    audio_service_.ResetDecoder();
    break;
```
- Kconfig.projbuild 增加 `config BARGE_IN_UPSTREAM bool default y`
- 注意：`OnIncomingAudio`（L401-405）不变（仍只在 speaking 收下行）；上行由 AFE→编码→send queue→SEND_AUDIO 事件驱动，MainEventLoop 的 SendAudio 在 speaking 也照常发（确认 SendAudio 无状态门控——当前无门控，OK）
- speaking 期间 AFE VAD 回调仍触发，如需可同步上报 vad 消息（复用 Task 1 通道，后端据此做打断可更准——推荐同时上报）

### 2.2 后端改动

**文件**：`XiaozhiWebSocketHandler.java`、`application.yml`

**改动**：
1. DeviceSession 增加：
```java
volatile long speakingStartedAt;
volatile int bargeinVoiceStreak;
```
2. vadTick 在 speaking 期间不再 return，改走打断检测（配置 `speech.bargein.enabled`）：
```java
if (ds.speaking && bargeinEnabled) {
    if (now - ds.speakingStartedAt < bargeinMinSpeakingMs) return; // 800ms 防误触
    // 复用 worker VAD（高阈值）或设备 vad start 消息（若固件已上报）
    boolean voice = deviceVadEnabled
        ? ds.deviceVadSpeaking
        : callWorkerVad(frames, bargeinThreshold /*600 可配*/);
    ds.bargeinVoiceStreak = voice ? ds.bargeinVoiceStreak + 1 : 0;
    if (ds.bargeinVoiceStreak >= bargeinConfirmTicks /*3*/) {
        log.info("barge-in detected device={}", deviceId);
        handleAbort(session, deviceId, "voice_bargein");  // 复用现有 abort 全链路（epoch++、清帧、tts stop）
        // 打断后自动进入 listening 等新话（AutoStop 模式固件 tts stop 后回 listening）
        ds.bargeinVoiceStreak = 0;
    }
    return;
}
```
3. `tts start` 时记 `ds.speakingStartedAt`；`tts stop`/abort 时清零 streak。
4. **无 AEC 自激对策（必须实测调参）**：
   - 麦克风会收到自己喇叭的声音 → 能量基线抬高。策略：进入 speaking 后前 800ms 采样能量作为噪声基线 `noiseFloor`，打断阈值 = max(固定 600, noiseFloor × 2.5)
   - 若误打断率压不住：退而求其次，bargein 仅在设备 vad start（神经 VAD，抗噪强于 RMS）触发时生效

**配置**：
```yaml
speech:
  bargein:
    enabled: false           # 灰度
    threshold: 600
    confirm-ticks: 3
    min-speaking-ms: 800
    noise-floor-ratio: 2.5
```

**验证**：
- 播放 TTS 期间保持安静 30s：不得误触发 abort（日志无 barge-in detected）
- 播放期间正常音量说话：≤300ms 内日志见 abort + 设备停播（tts stop）
- 误触发率真机实测 20 轮 ≤5% 才可默认开启

---

## Task 3：ASR 提速 —— SenseVoice 替换 whisper（worker 侧，后端零改动）

**收益**：ASR 800~2000ms → 100~300ms（SenseVoice-Small 10s 音频 CPU 约 70ms 量级）。

**文件**：
- `speech-worker/requirements.txt`（加 `funasr`、`modelscope`，或 onnx 路线加 `onnxruntime`）
- `speech-worker/main.py`
- `speech-worker/models/`（模型离线下载到本地，遵守 HF_HUB_OFFLINE 约定）

**改动**：
1. 环境变量驱动 provider：
```python
ASR_PROVIDER = os.getenv("ASR_PROVIDER", "whisper")   # whisper | sensevoice
```
2. lifespan 预热（main.py:78-87 扩展）：
```python
if ASR_PROVIDER == "sensevoice":
    from funasr import AutoModel
    sensevoice_model = AutoModel(
        model="iic/SenseVoiceSmall",
        model_revision="master",
        vad_model=None,            # 端点已由设备/后端负责，不重复 VAD
        disable_update=True,
        device="cpu",
    )
```
   模型缓存目录指向 `speech-worker/models/`（`MODELSCOPE_CACHE` 环境变量），保持离线加载约定。
3. `/internal/speech/asr/opus-frames`（main.py:347）内部按 provider 分支：
```python
if ASR_PROVIDER == "sensevoice":
    def _sensevoice_transcribe(wav_bytes):
        res = sensevoice_model.generate(
            input=io.BytesIO(wav_bytes),   # 或写临时文件，按 funasr 接口要求
            cache={},
            language="zh",
            use_itn=True,
            batch_size_s=60,
        )
        text = res[0]["text"]
        # SenseVoice 输出带 <|zh|><|HAPPY|><|Speech|> 等标签，需正则剥掉
        return re.sub(r"<\|[^|]+\|>", "", text).strip()
    text = await asyncio.to_thread(_sensevoice_transcribe, wav_bytes)
else:
    # 原 whisper 路径不动
```
4. 静音门控（max_rms<100 跳过）保留在 provider 分支之前。
5. 返回 JSON 的 `provider` 字段标 `sensevoice`，`latencyMs` 照记。

**验证**：
- curl 手工构造 opus 帧请求（或真机），对比同一段话 whisper vs sensevoice 的 text 与 latencyMs
- 准确率主观评测 20 句日常中文（含方言口音、短句、数字），准确率不低于 whisper base 才切换
- 切换方式：改环境变量重启 worker，后端无感；异常时切回 whisper

**远期可选项（本任务不做，记录）**：Paraformer-streaming 真流式 + 边说边转写；ASR 投机预生成。

---

## Task 4：TTS 常用语料缓存（worker 侧）

**收益**：greeting/绑定提示/确认语/填充音等固定文本 TTS 首帧 300~800ms → ~0ms。

**文件**：`speech-worker/main.py`

**改动**：
1. 缓存键：`md5(voice + rate + volume + text.strip())`，值：opus 帧列表（base64）
2. 两级缓存：内存 OrderedDict LRU（上限 200 条）+ 磁盘目录 `SPEECH_OUTPUT_DIR/tts_cache/<key>.json`
3. 在 `tts/opus-frames`（L445）与 `tts/opus-stream`（L487）入口查缓存：命中直接返回/吐帧；未命中正常合成后写缓存
4. 只对 `len(text) <= 50` 的文本启用缓存（长文本命中率低）
5. 后端预热（可选）：worker 启动后对 GREETING_TEXTS 列表预热合成（环境变量配置常用句）

**验证**：连续两次相同 greeting，第二次日志 `tts cache hit` 且 latencyMs≈0；真机唤醒问候明显更快。

---

## Task 5：MCP 工具调用线程剥离 + 超时收敛

**文件**：`XiaozhiWebSocketHandler.java`（callMcpTool L556-598）

**改动**：
1. MCP 工具执行从设备单线程 executor 剥离到独立池：
```java
private final ExecutorService mcpExecutor = Executors.newFixedThreadPool(4, ...);
```
2. `future.get(15s)` → `get(mcpTimeoutMs, ...)`，`mcpTimeoutMs` 默认 8000，yml 可配
3. 超时/异常文案保持回灌 LLM 的现有逻辑

**验证**：让 LLM 调一个不存在的设备动作，8s 内回"工具调用失败"且期间设备仍可被打断。

---

## 验收清单（P1 全部完成，真机 20 轮）

| 指标 | P0 后 | P1 目标 |
|---|---|---|
| 说完→出声 | ≤1.8s | **≤1.3s** |
| 端点等待 | 500ms | ≤300ms |
| ASR 耗时 | 0.8~2s | ≤300ms |
| 自由语音打断停播 | 不支持 | ≤300ms |
| 打断误触发率 | — | ≤5% |
| greeting 首响 | ~1s | ≤300ms（缓存命中） |

回退：设备 VAD、打断、SenseVoice、缓存各有独立开关；固件 BARGE_IN_UPSTREAM 可编译期关闭。
