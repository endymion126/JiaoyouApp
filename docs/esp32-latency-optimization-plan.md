# ESP32 语音交互延迟优化方案

> 针对两个用户反馈：
> 1. 唤醒词打断 ESP32 说话进入聆听后，识别用户语音有明显卡顿。
> 2. 正常说完话，设备从识别到回复等待时间过长，尤其 LLM 回复长文本时。
>
> 相关代码：`backend/.../device/XiaozhiWebSocketHandler.java`、`backend/.../llm/ZhipuLlmGateway.java`、`backend/.../chat/ChatService.java`、`speech-worker/main.py`、`esp32-main/main/application.cc`。

---

## 1. 当前延迟链路分解

一轮完整对话（用户说完话 → 设备开始发声回复）的串行链路：

```
设备上行 Opus 帧
  → [服务端 VAD 轮询端点检测]  vadTick 每 poll 轮询 + 静音确认
  → triggerReply: 整段 Opus 帧 base64 编码
  → [ASR] speech-worker /internal/speech/asr/opus-frames  整段 whisper 转写
  → sendStt
  → [LLM] ChatService.sendMessage → ZhipuLlmGateway.chat  同步全量生成
  → sendTtsState start + sentence_start
  → [TTS] speech-worker /internal/speech/tts/opus-frames  整句 edge-tts + opus 编码
  → sendTtsFrames  按 60ms/帧节流发送
  → sendTtsState stop
```

### 1.1 关键参数与现状（`application.yml` 默认 + 代码）

| 环节 | 现状 | 默认/特性 |
|------|------|----------|
| VAD 宽限期 `vadGraceMs` | 打断/听音启动后 N ms 内 `vadTick` 直接 return | `1000ms` |
| VAD 轮询 `vadPollMs` | 定时调 speech-worker VAD | `300ms` |
| VAD 静音确认 `vadSilenceMs` | 说完话后静音多久判定端点 | `1000ms` |
| ASR | 整段 Opus 一次送 whisper（base 模型 int8 CPU） | 非流式，整段 |
| LLM | `restTemplate.postForEntity` 同步，`ZhipuRequest` 无 `stream` 字段 | **非流式，全量** |
| TTS | `ttsOpusFrames` 整句 edge-tts 生成 + opus 编码，一次返回全部帧 | **非流式，整句** |
| 发帧 | `sendTtsFrames` 60ms/帧 | 实时播放，非延迟源 |

### 1.2 首字延迟估算（长文本场景）

- 当前：ASR(~0.8s) + LLM 全量(~3-8s) + TTS 全量(~1-3s) ≈ **5-12s** 才出第一个音。
- 问题 1 额外叠加：打断后 grace(≤1s) + poll(≤0.3s) + silence(1s) ≈ **+1.3-2.3s** 才开始 ASR。

---

## 2. 根因诊断

### 2.1 问题 1：打断后识别卡顿

`XiaozhiWebSocketHandler.startVad` 设 `vadGraceUntil = now + vadGraceMs`，`vadTick` 中 `if (now < ds.vadGraceUntil) return;` —— **打断转听后的 1 秒宽限期内完全不检测人声**。用户打断后立即说话，前 1 秒语音不被识别为 voice_start，端点检测被推迟。

叠加：
- `vadPollMs=300ms` 轮询粒度粗，端点判定最多滞后 300ms。
- `vadSilenceMs=1000ms` 静音确认偏长。
- 打断后 `handleAbort` 已清空 `ds.frames`，但 grace 期内的有效语音要等 grace 结束才被采样，体感"说了话没反应"。

> 注：grace 期本意是抑制唤醒词尾音/按键音误触，但打断场景下用户意图明确，1 秒过长。

### 2.2 问题 2：回复等待过长（LLM 长文本）

两个全量串行瓶颈：

1. **LLM 非流式**（主因）：`ZhipuLlmGateway.chat()`（`ZhipuLlmGateway.java:53-77`）用 `restTemplate.postForEntity` 同步等整个 `/chat/completions` 响应，`ZhipuRequest` 无 `stream` 字段。长回复必须全部生成完才返回。智谱 GLM 兼容 OpenAI 格式，**支持 `stream:true` SSE**，但未启用。
2. **TTS 非流式**：`speakReply` 调 `speechWorkerClient.ttsOpusFrames(reply)` 一次性把整句送 edge-tts 生成 + opus 编码，全部帧返回后 `sendTtsFrames` 才发第一帧。

首字延迟 = ASR + LLM 全量 + TTS 全量。长文本下 LLM 全量是最大头。

> 用户怀疑"没用 openai 流式处理方式"——**确认如此**，当前是同步全量调用。

---

## 3. 优化方案（分阶段）

### P0：打断端点检测优化（问题 1，低风险，可立即实施）

目标：消除打断后 grace 期卡顿，收紧端点检测延迟。

1. **打断转听用短 grace**：`handleAbort` 后设备发 `listen start` → `startVad`。新增 `DeviceSession.bargeinResume` 标记，`handleAbort` 置 true，`startVad` 据此用更短 grace（如 300ms），正常唤醒用原 1000ms。
2. **参数调优**（`application.yml`）：
   ```yaml
   device:
     vad:
       poll-ms: 150        # 300 → 150
       silence-ms: 700     # 1000 → 700
       grace-ms: 1000      # 正常唤醒保留
       bargein-grace-ms: 300  # 新增：打断转听专用
   ```
3. 预期：打断后端点检测启动延迟 ≤1s → ≤0.3s，整体端点判定快约 0.5-1s。

### P1：LLM 流式 + 按句 TTS（问题 2 核心，中等改动）

目标：首字延迟从"等全量"降为"等首句"。参考 `xiaozhi-server` 的流式按句发送（`sendAudioHandle.sendAudioMessage` 的 FIRST/MIDDLE/LAST 语义）。

1. **LLM 流式（SSE）**：`ZhipuLlmGateway` 新增 `streamChat(ChatContext, Consumer<String> onDelta)`，请求体设 `stream:true`，用 SSE 逐 token 接收 `choices[0].delta.content`。
2. **按句切分**：在流式 token 上做句子缓冲，遇到句末标点（。！？；…\n 及英文 .!?）即产出一个句子。
3. **按句 TTS**：复用现有 `ttsOpusFrames`（无需改 speech-worker 接口），每句单独 TTS。短句生成 ~0.3-0.5s。
4. **按句发送**：`XiaozhiWebSocketHandler` 改造 `speakReply` 为流式：
   - 首句：`sendTtsState start` → `sentence_start` → `sendTtsFrames`（FIRST）。
   - 中间句：`sentence_start` → `sendTtsFrames`（MIDDLE）。
   - 末句：LLM 流结束后 `sendTtsFrames`（LAST）→ `sendTtsState stop`。
   - 每句发送循环仍查 `ds.aborted`，打断即时生效。
5. **持久化**：流式 token 累积成完整 reply 后再落库（`ChatPersistenceService.saveMessage`），不影响现有聊天记录。
6. 预期首字延迟：ASR(~0.8s) + LLM 首句(~0.8s) + 首句 TTS(~0.4s) ≈ **2s**（vs 当前 5-12s）。

### P1-可选：TTS 流式（进一步降低单句 TTS 延迟）

`speech-worker` 用 edge-tts `Communicate.stream()` 流式产出音频块 + 实时 opus 编码，通过 chunked/SSE 流式返回帧。单句首帧延迟再降 ~100-200ms。改动 speech-worker 接口，性价比低于 P1 按句方案，列为可选。

### P2：设备侧端点检测（问题 1 终极方案，需改固件）

固件已具备 VAD（`application.cc:348 on_vad_change`，当前仅更新 LED）。扩展：设备在 `kListeningModeAutoStop` 下用本地 VAD 做端点，说完话直接发 `listen stop`（带 VAD 端点标记），服务端跳过轮询 VAD，直接 ASR。端点延迟从 poll+silace(~1.3s) 降为设备本地实时判定（~0.3-0.5s）。需改固件协议，属二期。

### P2-远期：流式 ASR

当前整段 whisper。远期可引入流式 ASR（如 paraformer-streaming / SenseVoice 流式），边说边转写，ASR 延迟趋近 0。改动大，列为远期。

---

## 4. 预期延迟对比

| 场景 | 当前 | P0 后 | P0+P1 后 |
|------|------|-------|----------|
| 打断后到开始 ASR | ~1.3-2.3s | ~0.5-0.8s | ~0.5-0.8s |
| 长文本首字延迟 | ~5-12s | ~5-12s | **~2s** |
| 长文本整体完成 | ASR+LLM全量+TTS全量 | 同左 | ASR+LLM全量+TTS全量（但首字早，体感流畅） |

---

## 5. 风险与对策

| 风险 | 对策 |
|------|------|
| P0 缩短 grace/silence 导致误端点（环境音/呼吸） | 参数可配置，先小幅调；保留 bargein 与正常唤醒分开 |
| P1 LLM 流式 SSE 解析异常 | 流式失败回退全量 `chat()`；按句缓冲容错 |
| P1 按句 TTS 句间衔接不自然 | 句切分保留标点；首句快速发声优先 |
| P1 流式与打断协同 | 每句/每帧查 `ds.aborted`，复用现有 sendTtsFrames 中断点 |
| P1 与工具调用（MCP）冲突 | 工具调用走 `chatWithToolLoop`（非流式），仅普通对话走流式；或工具结果后再流式总结 |

---

## 6. 实施优先级

1. **P0**（本批）：打断 grace 期 + 参数调优。低风险，立即缓解问题 1。
2. **P1**：LLM 流式 SSE + 按句 TTS + 流式发送。问题 2 根本解决，中等改动，建议紧随 P0。
3. **P1-可选**：TTS 流式接口。边际收益。
4. **P2**：设备侧端点检测（固件）、流式 ASR。远期。

---

## 7. 实现状态

### P0 已实施（问题 1 缓解）

改动文件：

- `backend/src/main/java/com/jiaoyou/emotion/device/XiaozhiWebSocketHandler.java`
- `backend/src/main/resources/application.yml`

已实现：

- 新增 `bargeinGraceMs`（默认 300ms）与 `DeviceSession.bargeinResume` 标记。
- `handleAbort` 置 `bargeinResume=true`，表示下一次 `startVad` 是打断转听。
- `startVad` 据此用 `bargeinGraceMs`（300ms）替代正常 `vadGraceMs`（1000ms），并在用完复位。打断后宽限期从 1s 降到 0.3s。
- 参数调优：`vad.poll-ms` 300→150、`vad.silence-ms` 1000→700，端点判定更快。
- `mvn compile` 通过。

预期：打断后到开始 ASR 的延迟从 ~1.3-2.3s 降到 ~0.5-0.8s。

### P1 已实施（问题 2 根本解决）

改动文件：

- `backend/src/main/java/com/jiaoyou/emotion/llm/LlmGateway.java`：新增 `streamChat(ChatContext, Consumer<String> onDelta)` 接口方法。
- `backend/src/main/java/com/jiaoyou/emotion/llm/ZhipuLlmGateway.java`：实现 `streamChat`，请求体设 `stream:true`，用 `restTemplate.execute` + `RequestCallback`/`ResponseExtractor` 流式读取 SSE（`data: {...}`），逐 token 解析 `choices[0].delta.content` 回调 `onDelta` 并累积完整 reply，最终返回 `LlmResult`（复用 `avatarStateFor`/`tagsFor`）。`ZhipuRequest` 新增 `Boolean stream` 字段。
- `backend/src/main/java/com/jiaoyou/emotion/chat/ChatService.java`：新增 `streamSendMessage(userId, sessionId, content, onDelta)`，保存 USER 消息 → 流式生成（回调透传 delta）→ 保存完整 ASSISTANT 消息 → 刷新记忆摘要。流式失败/空回退兜底。
- `backend/src/main/java/com/jiaoyou/emotion/device/XiaozhiWebSocketHandler.java`：`speakReply` 改调 `streamSpeakReply`：
  - 工具调用（MCP）路径仍走全量 `chat()` + 整句 TTS（保持工具循环语义）。
  - 普通对话路径走 `chatService.streamSendMessage`，用 `SentenceSplitter` 按句末标点（。！？；…\n.!?;）切分，每句单独 `ttsOpusFrames` + `sendTtsFrames`，首句前发 `tts start`、末句后发 `tts stop`。
  - 每句/每帧查 `ds.aborted`，打断即时生效；LLM 流结束 flush 残句；全程无句则兜底整句。
- `mvn compile` 通过。

预期：长文本首字延迟从 ~5-12s 降到 ~2s（ASR + LLM 首句 + 首句 TTS），后续句边生成边播。

注：流式期间 `ds.aborted` 后 onDelta 不再发 TTS，但 HTTP SSE 流会读完（无法中途取消连接），已生成内容仍会落库为完整回复。

---

## 8. 第二轮优化（基于真机日志诊断）

真机日志暴露三个根因，已修复：

### 8.1 流式从未生效（长文本慢主因）

日志显示每次回复都是 `reply_done (tool-loop)`：设备注册了 5 个 MCP tools，`streamSpeakReply` 检测到 tools 非空就走全量 `chatWithToolLoop`（`restTemplate.postForEntity` 同步全量），流式被完全跳过。

修复：`streamSpeakReply` 改为**总是流式**，带 tools 调 `streamSendMessageWithTools` → `ZhipuLlmGateway.streamChat(ctx, tools, executor, onDelta)`：流式 SSE 带 tools，若 LLM 返回 `tool_calls` 则回退 `chatWithToolLoop` 全量工具循环；否则流式按句 TTS。普通对话（不调工具）走流式，工具调用仍可用。

### 8.2 打断后仍播报"你好，我在听"

唤醒词打断后设备发 `listen detect`，服务端 `handleListen.detect` 走 `speakGreeting` 播报问候语，多余。

修复：`detect` 时检查 `ds.bargeinResume`（打断后标记），为 true 则直接 `startVad` 进入聆听，跳过 greeting。

### 8.3 VAD 误识别 + ASR 幻觉（没说话也识别出内容）

日志显示底噪 `maxRms=271 > threshold=250` 被判 voice 误触发 ASR，whisper 对噪音产生幻觉（`红色蜜蜂有点红色蜜蜂`）。

修复：
- `vad.threshold` 250→500（过滤底噪）。
- 新增 `voice-confirm-ticks=2`：连续 2 个 poll 周期 voice 才算语音开始，防瞬时噪音误触发。
- `speech-worker` whisper 加 `condition_on_previous_text=False, vad_filter=True`，抑制重复幻觉。

改动文件：`LlmGateway.java`、`ZhipuLlmGateway.java`、`ChatService.java`、`XiaozhiWebSocketHandler.java`、`application.yml`、`speech-worker/main.py`。`mvn compile` 通过。

需重新部署 backend 并重启 speech-worker 生效。

---

## 9. 彻底关闭上一轮流式（epoch + 取消信号）

问题：唤醒词打断后流式仍在推送。

根因：`handleAbort` 置 `aborted=true`，但打断后设备发 `listen detect`/`listen start`，`handleListen` 复位 `aborted=false`，导致**旧的流式回复线程**（LLM SSE 流仍在读、onDelta 仍在回调）看到 `aborted=false` 后继续推送 TTS 帧。

修复：引入**回复轮次 epoch + 取消信号 cancelled**。

- `DeviceSession.replyEpoch`（volatile long）：`handleAbort` 时 `replyEpoch++`，使所有旧轮次失效。
- `streamSpeakReply`/`speakGreeting`/`speakBindingPrompt` 开头捕获 `myEpoch = ds.replyEpoch`。
- `cancelled = () -> ds.aborted || ds.replyEpoch != myEpoch`：即使 `aborted` 被新一轮复位，旧任务的 `myEpoch != ds.replyEpoch` 仍判定已取消。
- `LlmGateway.streamChat` 增加 `BooleanSupplier cancelled` 参数，`ZhipuLlmGateway` 的 SSE 读循环每行检查 `cancelled.getAsBoolean()` 后 `break`，**立即停止读取 LLM 流**（彻底切断推送源头）。
- `onDelta` 回调、`speakOneSentence`、`sendTtsFrames` 均检查 `cancelled`/`replyEpoch`，停止处理新句与发帧。
- `sendTtsFrames` 增加 `myEpoch` 参数，发帧循环检查 `ds.aborted || ds.replyEpoch != myEpoch` 即 `break`。

效果：打断时 `replyEpoch++` → 旧流式任务在下一个 SSE 行/帧检查点立即停止读 LLM 与发 TTS，设备收到 `tts stop` 停止播放；新一轮用新 epoch 正常工作，新旧不串扰。

改动文件：`LlmGateway.java`、`ZhipuLlmGateway.java`、`ChatService.java`、`XiaozhiWebSocketHandler.java`。`mvn compile` 通过。

## 10. 修复“回复一半自动进入待命”（stale speakReply 误启 VAD）

### 问题现象
唤醒词打断后，设备进入聆听、识别指令、开始流式回复，但回复进行到一半时自动进入待命（session 被关闭）。

### 根因
`DeviceSession.worker` 是单线程执行器。唤醒词打断发生在上一轮 `speakReply`（epoch=N）仍在 worker 上执行（ASR/流式 TTS）期间：

1. `handleAbort`：`aborted=true`、`replying=false`、`replyEpoch++`（→N+1）。
2. 设备发 `listen start` → `handleListen.start`：`aborted=false`、`startVad`（`vadActive=true`）。
3. 用户说话 → `triggerReply(新轮)`：`replying=true`，把新 `speakReply`（epoch=N+1）提交到 worker，排在旧 `speakReply` 之后。
4. 旧 `speakReply`（epoch=N）的 `finally` 执行：`if (!aborted)` 此时为 true（步骤 2 已重置），于是错误地调用 `startVad` → 把 `replying` 重置为 false、`vadActive=true`、重新调度 `vadTick`。
5. 新轮回复开始流式播放，但被旧轮误启的 `vadTick`（`replying=false`）在跑：无语音 → `now - vadListenStart >= vadMaxListenMs` → `xiaozhi_vad_timeout_no_voice` → `closeSession` → 待命。

日志特征：`stream_chat_start epoch=N+1` → `stream_sentence` → `xiaozhi_vad_timeout_no_voice -> closing session to standby`。

### 修复
文件：`XiaozhiWebSocketHandler.java`

1. `speakReply` 入口捕获 `myEpoch = ds.replyEpoch`，并在两处加 epoch 守卫：
   - 空文本分支的 `sendTtsState("stop")`：仅当 `!aborted && replyEpoch==myEpoch` 才发送，避免陈旧回复把新轮的 `speaking` 置假。
   - `finally` 中的 `startVad`：仅当 `!aborted && replyEpoch==myEpoch` 才重启 VAD；epoch 不匹配时打印 `xiaozhi_speak_reply_stale`，不再误启 VAD。这是根因修复。
2. `vadTick` 两处早退守卫增加 `ds.speaking`（双重保险）：`if (!vadActive || replying || speaking || !session.isOpen()) return;`。即使 VAD 被误启，只要新轮正在播放 TTS（`speaking=true`），`vadTick` 也会立即退出，不触发待命超时。

### 验证要点
- 打断后日志应出现 `xiaozhi_speak_reply_stale`（旧轮 epoch 与当前不等），且不再出现 `xiaozhi_vad_timeout_no_voice` 夹在 `stream_sentence` 之间。
- 正常一轮对话不受影响：正常结束时 `replyEpoch==myEpoch` 且 `!aborted`，`finally` 照常 `startVad`。
- `mvn compile` 通过。

### 遗留（非本次范围）
- “打断后再识别语音仍慢”：主要是 whisper 整段 ASR（约 2–4s）+ VAD 静音 700ms 的固有延迟，需流式 ASR 或设备端端点检测（P2，未做）。
- whisper 静音幻觉：需确认 speech-worker 已重启使 `condition_on_previous_text=False, vad_filter=True` 生效。

## 11. 降低打断后再识别延迟 + 抑制 whisper 静音幻觉

### 问题
- 打断后再识别语音耗时过长：whisper 整段 ASR（默认 beam_size=5）阻塞 2-4s，且在 async 端点里同步执行，阻塞 FastAPI 事件循环（连带影响 VAD 轮询）。
- 偶尔没说话却识别出内容（如「給我講個故事吧給我講個故事」）：whisper 在静音/噪声上的经典幻觉。

### 根因
- `speech-worker` 的 `asr/opus-frames` 端点直接同步调用 `model.transcribe`（beam_size 默认 5），耗时高；且 `async def` 里同步阻塞，饿死事件循环。
- 幻觉主因是 `condition_on_previous_text=True`（重复型幻觉）+ 静音段送入 whisper。代码已改为 `False` + `vad_filter=True`，但需重启 worker 生效。

### 修复（`speech-worker/opus_codec.py`、`speech-worker/main.py`）
1. 静音门控：新增 `decode_opus_frames_to_wav_with_energy`，解码时顺带统计 `max_rms`。`asr/opus-frames` 在调用 whisper 前，若 `max_rms < ASR_SILENCE_RMS`（默认 100）直接返回空（provider=`silence-skipped-opus`），既防幻觉又省下整段 ASR 时间。
2. whisper 提速：`transcribe` 增加 `beam_size=1, best_of=1, without_timestamps=True`。设备 opus 路径用 `WHISPER_DEVICE_BEAM_SIZE`（默认 1，贪心解码，约 2x 提速）；文件上传路径用 `WHISPER_BEAM_SIZE`（默认 5，保持原精度）。均可环境变量覆盖。
3. 不阻塞事件循环：`asr` 与 `asr/opus-frames` 的 whisper 调用改为 `await asyncio.to_thread(...)`，ASR 期间 VAD/健康检查等端点不再被阻塞，降低并发抖动。

### 验证
- `python -m py_compile opus_codec.py main.py` 通过；venv 导入 `main` 成功。
- 日志：静音段出现 `asr_silence_skipped`；设备 ASR 的 `provider` 为 `faster-whisper-opus`，`latencyMs` 明显下降。
- 务必重启 speech-worker，否则旧进程仍用 `condition_on_previous_text=True`，幻觉不会消失。

### 仍受限于架构（非本次）
- 端点检测 `silence-ms=700ms` 是用户停说后的固有等待；进一步降低需设备端端点检测或更激进静音阈值（有截断风险，未改）。
- ASR 仍是整段识别（非流式）；首字延迟=停说->700ms->ASR(现在约 1-2s)->LLM 流式首 token。真正流式 ASR 对首字延迟提升有限（LLM 仍需完整文本），故 beam_size 提速是更务实方向。
