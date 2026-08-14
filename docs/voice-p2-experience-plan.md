# P2 真人互动体验拟真开发方案（2~4 周）

> 目标：感知延迟 ≤1.0s，对话有"人味"——会思考、会接话、被打断能自然衔接、语气有情绪
> 关联：voice-chat-full-analysis-and-optimization.md 第 6 节 P2
> 前置：P0 + P1 已完成（设备 VAD、快速 ASR、打断、缓存已就位）

---

## Task 1：思考填充音（filler）★ 感知延迟杀手锏

**原理**：LLM 首 token 慢时（>800ms），先播一句预缓存的"嗯…让我想想/我想一下"，真人对答中填补沉默的自然手段。感知延迟 = filler 首帧时间（缓存命中 ≈ 100ms 内）。

**文件**：`XiaozhiWebSocketHandler.java`

**改动**：
1. 填充语料（yml 可配，按场景选句）：
```yaml
speech:
  filler:
    enabled: true
    delay-ms: 800
    texts:
      - "嗯，我想想。"
      - "让我想一下。"
      - "嗯……"
```
2. speakReply 流程改造：
   - 进 LLM streamChat 前启动 `fillerFuture = scheduler.schedule(delayMs)`：
```java
ScheduledFuture<?> fillerFuture = scheduler.schedule(() -> {
    if (ds.replyEpoch != myEpoch || ds.llmFirstDeltaAt != 0) return;
    ds.fillerPlayed = true;
    String text = pickFiller(ds);   // 随机/轮换，避免每轮同一句
    sendTtsStart(session);
    sendTtsFramesStream(session, deviceId, text, myEpoch);  // 走 P1 缓存，命中秒播
}, fillerDelayMs, MILLISECONDS);
```
   - LLM 首个 onDelta 到达：`ds.llmFirstDeltaAt = now; fillerFuture.cancel(false);`
     - 若 filler 已在播：不 abort（会闪断），把正式首句排在 filler 播完后衔接（filler 的 tts 流结束后继续正式流，中间不发 tts stop，只发 sentence_start，设备端无感）
   - LLM 全流程结束/abort：确保 cancel
3. epoch 取消兼容：filler 与正式回复共用同一 replyEpoch，打断一视同仁。
4. 依赖 P1 Task 4 的 TTS 缓存保证 filler 文本必命中（worker 预热列表加入 filler 语料）。

**验证**：构造慢 LLM（prompt 加长或 mock 延迟 2s）：说完 800ms 后设备先出"嗯，我想想。"，随后正式回答无缝衔接；快 LLM 时 filler 不出现；打断发生在 filler 期间时正常 abort。

---

## Task 2：打断后的上下文自然衔接

**问题**：现在 abort 后直接清场，下一轮 LLM 不知道自己刚才被打断，会重播整段，体验机械。

**文件**：`XiaozhiWebSocketHandler.java`、`ChatService.java`

**改动**：
1. abort 处理时记录断点：
```java
ds.lastAbortedAt = System.currentTimeMillis();
ds.lastAbortedSentence = ds.currentSpeakingText;   // speakOneSentence 时持续更新此字段
ds.lastAbortedFullText = ds.accumulatedReplyText;  // 本轮已累计的完整回复
```
2. 下一轮 `buildChatMessages`（ChatService L459-517）前组装 systemHint（复用现有动态 hint 机制 L953-965）：
```
（你上一句回复说到一半被用户打断了。已播出的部分：「<lastAbortedSentence 截 50 字>」。除非用户追问，不要重复已播内容，自然衔接或回应用户的新话。）
```
   - 仅当 `now - lastAbortedAt < 120s` 注入，过期清除
3. ChatPersistence：被打断的 AI 回复落库时标注 `interrupted=true`（chat_message 加列，migration 新文件），摘要时提示 LLM 该条不完整。

**验证**：设备播放长回复中途打断，紧接着说"你刚才想说啥？"——LLM 应基于断点续述而非从头重播；说别的则自然接新话题。

---

## Task 3：情绪感知 TTS

**目标**：回复语气跟随内容情绪（开心/温柔/安慰/活泼），设备表情（已有 llm{emotion} 通道）与语音情绪一致。

**设计**：后端在 LLM 非流式小模型侧做"情绪预判"成本太高，改为**LLM 主流程内联标签**：
1. system prompt（人设"小晴"）追加约定：
```
你的每次回复，第一行单独输出一个情绪标签，格式 [emotion:happy|sad|gentle|excited|neutral]，第二行起为正式回复。
```
2. SentenceSplitter 之前截获首个 delta 流的标签行（正则 `^\[emotion:(\w+)\]`），解析后：
   - 发 `llm{emotion}` 下行（设备表情，协议已支持，application.cc:460-466）
   - 记录 `ds.currentEmotion`，作为本轮回复 TTS 的 voice/style 参数
   - 标签行不进 SentenceSplitter、不 TTS
3. TTS 情绪映射（worker 侧）：
   - edge-tts 路线：多音色/参数映射表（yml 可配）：
```yaml
speech:
  tts:
    emotion-voices:
      neutral: "zh-CN-XiaoxiaoNeural"
      happy:   "zh-CN-XiaoxiaoNeural"   # 可配 rate=+10%
      gentle:  "zh-CN-XiaoxiaoNeural"   # rate=-5%
      excited: "zh-CN-XiaoyiNeural"
```
   - `/tts/opus-stream` 与 `/tts/opus-frames` 请求体加可选 `voice`、`rate` 字段（SpeechWorkerClient 同步加），worker 透传 edge-tts Communicate
   - 情绪→参数映射放后端 yml，worker 保持 dumb pipe
4. 容错：LLM 没输出标签 → neutral；标签解析失败 → 原文照播（正则剥离失败时保护）。

**验证**：对设备说"我今天考试过了！"→ 回复语气明显上扬且设备表情 happy；说"我有点难过"→ 语气放缓。日志见 emotion 解析记录。

---

## Task 4：听感连续性打磨（小项打包）

1. **回复句间气口**：连续两句 TTS 之间当前是"上一句帧发完立刻下一句"。在 sendTtsFramesStream 句尾追加 1~2 帧静音 opus 帧（60ms 静音），模拟真人换气。worker 提供 `GET /internal/speech/silence-frame` 或直接后端内置 60ms 静音 opus 常量。
2. **首句抢跑**：LLM prompt 约定"回复的第一句尽量短（<15字）"，SentenceSplitter 首句更快凑齐 → 首句 TTS 更早。
3. **stt 早显**：ASR 结果一出立刻发 `stt{text}`（现状已是），设备屏显用户文本，给人"已被听懂"的即时反馈——保持，不回归。
4. **唤醒后 greeting 与 VAD 并行**：确认 listen.detect 路径 greeting 播放不阻塞 vadTick 启动（latency 文档曾修过，回归验证）。

**验证**：长多句回复听感句间有自然停顿；首句平均长度变短、tts_first 提前 100~300ms。

---

## Task 5：全双工（realtime 模式）可行性评估与决策

**说明**：固件已支持 `kListeningModeRealtime`（application.cc:273，aec 可用时边说边听）。Otto 板无设备 AEC → 真全双工需要：
- 方案 a：硬件带参考通道的 codec 板（如 ESP32-S3-Korvo）→ 编译 `CONFIG_USE_DEVICE_AEC` → realtime 模式直接可用，后端 P1 的打断检测天然适配
- 方案 b：服务端 AEC（`CONFIG_USE_SERVER_AEC`，协议 v2 带 timestamp）→ worker 需实现 AEC，工作量大，不推荐现阶段
- 方案 c（现状近似）：P1 的"上行常开 + 服务端打断检测"半双工，已覆盖 80% 场景

**本任务交付**：一份评估结论（补到本文档末节），若用户有换板计划则出 a 的固件配置清单；否则明确"P2 不做真全双工，c 方案定型"。

---

## Task 6：延迟可观测看板（贯穿 P2 的度量闭环）

**文件**：`XiaozhiWebSocketHandler.java`、日志分析靠手工

**改动**：
1. P0 的 LATENCY 单行日志扩展为全链路：
```
LATENCY device=xx endpoint=280 asr=210 llm_first=640 tts_first=180 filler=0 total=1310 interrupted=false emotion=happy
```
   字段：endpoint（设备 vad stop→判结束）、asr、llm_first、tts_first、filler 是否播放、total（说完→首帧下发）、是否被打断、情绪
2. 每天手工 `grep LATENCY logs/xxx.log | awk ...` 出 P50/P95（内联命令即可，不写脚本服务）：
```bash
grep LATENCY backend/logs/app.log | grep -o 'total=[0-9]*' | cut -d= -f2 | sort -n | awk '{a[NR]=$1} END{print "P50="a[int(NR*0.5)], "P95="a[int(NR*0.95)], "N="NR}'
```
3. worker 侧 `tts_stream_first_frame latencyMs`、`asr latencyMs` 日志已有，交叉对照。

**验收基准线（P2 完成标准）**：

| 指标 | 目标 |
|---|---|
| total P50（说完→出声） | ≤1.0s（filler 场景感知 ≤0.3s） |
| total P95 | ≤2.0s |
| 打断停播 | ≤300ms |
| 打断后新回答首响 | ≤1.5s |
| 误打断率 | ≤5% |
| 多轮情绪一致主观评测 | 通过 |

---

## 风险与依赖

- filler 滥用会显啰嗦：delay-ms 不宜低于 600ms；连续多轮 filler 时换句（pickFiller 轮换）
- 情绪标签依赖 LLM 遵从度：GLM-4.7-Flash 指令遵循需实测，失败率 >10% 则降级为后端关键词启发式判情绪
- 打断衔接的 prompt 注入不能进长期记忆（只当轮有效），避免污染画像
- 真全双工依赖硬件决策，需用户拍板
