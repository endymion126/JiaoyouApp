# P0 语音延迟快赢开发方案（1~2 天）

> 目标：说完→出声从 2.5~5.3s 降到 1.6~1.8s，不改架构、不动固件，全部后端/配置层改动
> 关联文档：voice-chat-full-analysis-and-optimization.md 第 6 节 P0
> 原则：每项独立可回退，全部参数走 application.yml 可配，灰度开关先行

---

## Task 0：延迟打点基线（先做，后续所有优化靠它验证）

**目的**：每轮对话输出一行结构化延迟日志，作为优化前后对比依据。

**文件**：`backend/src/main/java/com/jiaoyou/emotion/device/XiaozhiWebSocketHandler.java`

**改动**：
1. DeviceSession 内部类增加字段：
```java
volatile long tListenEnd;     // VAD 判定说话结束时刻
volatile long tAsrDone;       // ASR 返回时刻
volatile long tLlmFirstDelta; // LLM 首个 delta 时刻
volatile long tTtsFirstFrame; // TTS 首帧下发时刻
```
2. 在对应位置赋值（`System.currentTimeMillis()`）：
   - vadTick 判结束分支（现 vadSilenceMs 超时处，约 L700 附近）
   - `asrOpusFrames` 返回后（listen.stop 处理内，L193-250 区间）
   - streamChat onDelta 首次回调处
   - `sendTtsFramesStream` 发出第一个 BinaryMessage 处
3. `tts stop` 发出前打一行：
```java
log.info("LATENCY device={} endpoint->asr={}ms asr={}ms llm_first={}ms tts_first={}ms total={}ms",
    deviceId, ..., tTtsFirstFrame - tListenEnd);
```

**验证**：真机说一句话，backend 日志 grep `LATENCY` 应见一行 5 个数值。优化前先记录 10 轮基线。

---

## Task 1：VAD 调用连接池化 + 调度池扩容

**问题**：VAD 每 150ms 一次同步 HTTP，`SimpleClientHttpRequestFactory` 每次新建 TCP；调度池仅 2 线程（XiaozhiWebSocketHandler L74-78）。

**文件**：
- `backend/pom.xml`（加依赖）
- `backend/src/main/java/com/jiaoyou/emotion/speech/SpeechWorkerClient.java`（L47-50）
- `backend/src/main/java/com/jiaoyou/emotion/device/XiaozhiWebSocketHandler.java`（L74-78）
- `backend/src/main/resources/application.yml`

**改动**：
1. pom.xml 加：
```xml
<dependency>
    <groupId>org.apache.httpcomponents.client5</groupId>
    <artifactId>httpclient5</artifactId>
</dependency>
```
2. SpeechWorkerClient 两个 RestTemplate 全部改为池化：
```java
PoolingHttpClientConnectionManager cm = new PoolingHttpClientConnectionManager();
cm.setMaxTotal(100);
cm.setDefaultMaxPerRoute(50);
CloseableHttpClient httpClient = HttpClients.custom()
    .setConnectionManager(cm)
    .evictIdleConnections(TimeValue.ofSeconds(30))
    .build();
HttpComponentsClientHttpRequestFactory factory = new HttpComponentsClientHttpRequestFactory(httpClient);
factory.setConnectTimeout(3000);
// vadRestTemplate: read 5s；主 restTemplate: read 取 speech.worker.timeout-ms
```
3. VAD 调度池改可配：
```java
@Value("${speech.vad.scheduler-pool-size:8}")
private int vadSchedulerPoolSize;
// newScheduledThreadPool(vadSchedulerPoolSize, ...)
```
4. application.yml 增加：
```yaml
speech:
  vad:
    scheduler-pool-size: 8
```

**验证**：起后端 + worker，真机连续说话 2 分钟，`netstat -an | grep 8091 | wc -l` 应稳定在小数值（连接复用），日志无 connect timeout。

---

## Task 2：VAD 参数微调 + 全部外置

**文件**：`XiaozhiWebSocketHandler.java`、`application.yml`

**改动**：
1. `vadSilenceMs` 700 → **500**（voice-confirm-ticks=2 防抖已存在，句中换气 <600ms 由 voiceStarted 状态保持容忍，实测调）
2. 确认以下参数全部从 yml 读取（已外置的跳过）：`vad-poll-ms: 150`、`vad-silence-ms: 500`、`vad-idle-timeout-ms: 300000`（见 Task 3）、`bargein-grace-ms: 300`、`wake-grace-ms: 1000`
```yaml
speech:
  vad:
    poll-ms: 150
    silence-ms: 500
    idle-timeout-ms: 300000
    idle-close-connection: false   # Task 3 用
```

**验证**：真机正常语速说话，句间停顿 0.6~1s 不应被截断；说完到 stt 日志出现的间隔应比基线少 ~200ms。

---

## Task 3：WS 通道保活（消除每轮重连）

**问题**：VAD 空闲 30s 后端主动关连接（L743-756），下一轮对话要 TCP+WS+hello 重建（100~400ms），且固件回 idle 后靠唤醒词重新 OpenAudioChannel。

**设计**：空闲超时后**只停 VAD、标记 standby、保持 WS 不断**；每 20s 后端发心跳保持固件侧 `last_incoming_time_` 新鲜（websocket_protocol.cc IsTimeout 依赖它）；设备下次 `listen start` 直接复用通道。

**文件**：`XiaozhiWebSocketHandler.java`

**改动**：
1. vadTick 空闲超时分支（L743-756）：
```java
if (idleCloseConnection) {
    // 原逻辑：protocol close
} else {
    ds.vadActive = false;          // 停 vadTick
    ds.standby = true;
    log.info("device {} enter standby, ws kept alive", deviceId);
    return;                        // 不再 schedule 自己
}
```
2. 每会话心跳：连接建立时起 `scheduleAtFixedRate(20s)` 发 `{"type":"ping"}`（固件 OnIncomingJson 对未知 type 仅 LOGW，无副作用；last_incoming_time_ 会刷新）。连接关闭时 cancel。
3. 收到 `listen start/detect` 时若 `standby=true`：复位标志、重启 vadTick（现有启动逻辑抽出复用）。
4. `handleTextMessage` 增加对固件可能回发的 pong 忽略（固件不会回，防御性）。

**固件侧**：无需改动。idle 时固件保持通道，电源管理已在通道打开时 `SetPowerSaveMode(false)`（application.cc:407）。

**风险**：长时间挂着连接的服务端会话占用内存（ds.frames 等）——standby 时清空 frames；设备断电/断网由 WS 底层 onClose 清理（现有逻辑）。

**验证**：真机唤醒对话一轮，静置 60s（>原 30s 超时），再唤醒说话：日志不应出现新的 WS 握手（无 afterConnectionEstablished），hello 不重现；第二轮首响 LATENCY total 应比首轮小。

---

## Task 4：TTS 下发节奏自适应（时间轴定速替代固定 sleep）

**问题**：`sendTtsFramesStream` 每帧 `Thread.sleep(60ms)`（L1075）——worker 产帧慢时空等放大延迟，产帧快时又可能冲垮设备 40 帧（2.4s）缓冲上限。

**设计**：按"音频时间轴 vs 墙钟"定速，目标保持设备端约 300~400ms 缓冲：
```java
long streamStartMs = System.currentTimeMillis();
long sentAudioMs = 0;
final long LEAD_MS = 350; // 设备端目标缓冲，yml 可配 speech.tts.lead-ms
for (每帧 frame) {
    if (epochCancelled) break;                    // 现有取消逻辑保留
    session.sendMessage(new BinaryMessage(frame));
    sentAudioMs += 60;
    long ahead = sentAudioMs - (System.currentTimeMillis() - streamStartMs);
    if (ahead > LEAD_MS) {
        Thread.sleep(Math.min(ahead - LEAD_MS, 60));
    }
    // ahead <= LEAD_MS 时立即发下一帧（追赶）
}
```
- `sendTtsFrames`（整段路径，L1094-1119）同样改造。
- 被打断时 epoch 检查位置不变。

**文件**：`XiaozhiWebSocketHandler.java`（L1075 附近、L1094-1119）、`application.yml`

**验证**：长回复（>10s 语音）播放无卡顿、无截断；LATENCY 日志 tts_first 与之前相当或更小；设备日志无 `decode queue full` 类警告。

---

## Task 5：LLM prompt 瘦身（降首 token）

**文件**：`ChatService.java`（L393-413、L459-517）、`application.yml`

**改动**（全部做成 yml 可配，默认值即新策略）：
```yaml
chat:
  context:
    chat-history-count: 4        # 原 6
    chat-history-token-budget: 1200  # 原 1500
    chat-memory-max-chars: 600   # 原 1000
    task-memory-max-chars: 0     # TASK 意图不注入长期记忆画像，原 800
    task-summary-max-chars: 200  # 不变
    chat-summary-max-chars: 400  # 不变
```
- `buildChatMessages` 读取上述配置；TASK 意图跳过 memory 注入分支。
- 工具 schema 精简（ZhipuLlmGateway buildServerTools L459-475）：每个工具 description 压到一句话，参数 description 删除冗余示例。MCP 工具 description 在注册时截断到 80 字（registerMcpTools L364-399）。

**验证**：日志打印组装后 prompt 总估算 token（已有估算函数 L679-696），对比优化前应降 30%+；GLM 首 delta 时间（LATENCY.llm_first）应降 200~500ms。主观确认多轮聊天不"失忆"。

---

## 验收清单（P0 全部完成后真机实测 10 轮）

| 指标 | 基线 | P0 目标 |
|---|---|---|
| 说完→出声 total（LATENCY 日志） | 2.5~5.3s | ≤1.8s |
| 第二轮及以后对话首响 | 含重连开销 | 明显快于首轮（无重连） |
| 句中 0.6~1s 停顿 | 不截断 | 不截断 |
| 长回复播放 | 无卡顿 | 无卡顿 |
| worker 连接数 | 每 150ms 新建 | 复用稳定 |

回退方式：以上全部经 yml 配置控制，恢复旧值即回退，无需改代码。
