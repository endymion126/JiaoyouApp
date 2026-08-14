# LLM 调用设备 MCP 与 Tools 全流程分析

> 分析对象：JiaoyouApp（小晴情绪陪伴机器人，ESP32 + Spring Boot 后端 + 智谱 GLM）
> 覆盖：从 WebSocket 连接到 LLM 决策调用工具、后端工具/MCP 工具执行、结果回传 LLM、流式 TTS 播放的完整链路。

---

## 一、架构与组件

| 组件 | 位置 | 职责 |
|---|---|---|
| ESP32 固件 | `esp32-main/main/` | 设备端：音频采集/VAD、WebSocket 通信、MCP Server、硬件工具执行 |
| 后端 WebSocket | `backend/.../device/XiaozhiWebSocketHandler.java` | 设备会话管理、VAD 轮询、ASR/TTS 调度、MCP 协议代理、LLM 工具编排 |
| ChatService | `backend/.../chat/ChatService.java` | 对话上下文构建、消息持久化、LLM 网关调用 |
| LLM 网关 | `backend/.../llm/ZhipuLlmGateway.java` | 智谱 GLM 流式调用、多轮 function calling |
| Speech Worker | `speech-worker/main.py` (FastAPI, :8091) | ASR(whisper) / TTS(edge-tts) / VAD |

**两种工具来源：**
- **后端工具**：在 Java 侧直接执行（提醒、留言等业务工具）
- **设备 MCP 工具**：后端通过 MCP 协议把 `tools/call` 发到 ESP32，ESP32 执行硬件动作后回传结果

---

## 二、连接建立与 MCP 握手

```
设备                           后端(XiaozhiWebSocketHandler)              说明
 |  -- WS connect --------------------------------------------> |   afterConnectionEstablished
 |  -- {"type":"hello","features":{"mcp":true}} --------------> |   handleHello
 |                                                              |   检测 mcp 支持 -> new McpClient()
 |  <----------- {"type":"mcp","payload":initialize(id=1)} --- |   sendMcpInitialize(含 vision url/token)
 |  ParseMessage(initialize) -> ParseCapabilities               |   配置 camera.ExplainUrl
 |  ------------ {"type":"mcp","payload":{id:1,result:...}} ---> |   handleMcp: id=1 -> "mcp_initialized"
 |  <----------- {"type":"mcp","payload":tools/list(id=2)} ---- |   sendMcpToolsList
 |  GetToolsList (分页, max 8000B/页, nextCursor)                |
 |  ------------ {id:2,result:{tools:[...],nextCursor}} ------> |   registerMippTools(注册工具)
 |                                                              |   若有 nextCursor -> 继续请求下一页
 |  <----------- tools/list(id=N, cursor=...) ---------------- |   (循环直到无 nextCursor)
 |  ------------ {id:N,result:{tools:[...]}} -----------------> |   mcpClient.ready = true (工具就绪)
```

**关键代码：**
- 后端握手：`XiaozhiWebSocketHandler.handleHello` (:275)、`sendMcpInitialize` (:329)、`sendMcpToolsList` (:349)、`registerMcpTools` (:363)
- 后端响应分发：`handleMcp` (:284) — id=1 为 initialize，id=2 为 tools/list，其余匹配 `mc.pending` 完成 future
- 设备端解析：`mcp_server.cc:ParseMessage` — initialize/tools/list/tools/call 三个 method
- 设备端工具列表分页：`mcp_server.cc:GetToolsList` — 单页 8000 字节上限，超出用 `nextCursor` 续页
- 设备端回传：`McpServer::ReplyResult/ReplyError` -> `Application::SendMcpMessage` -> `Protocol::SendMcpMessage`(包装成 `{type:"mcp",payload:...}`) -> `SendText`

---

## 三、工具来源清单

### 后端工具（`buildServerTools`，:443）
直接在 Java 执行，不经过设备：

| 工具 | 用途 |
|---|---|
| `create_reminder` | 创建定时提醒 |
| `list_reminders` | 列出未播报提醒（仅文字） |
| `cancel_reminder` | 取消提醒 |
| `play_due_reminders` | 语音朗读已到点提醒 |
| `play_pending_messages` | 语音朗读小程序未读留言 |
| `send_voice_message_to_app` | 把当前语音作为留言发到小程序 |

### 设备 MCP 工具（`collectTools` 从 `ds.mcpClient.tools` 取）

**通用工具**（`mcp_server.cc:AddCommonTools`）：
- `self.get_device_status` / `self.audio_speaker.set_volume`
- `self.screen.set_brightness` / `self.screen.set_theme`
- `self.camera.take_photo`（拍照+视觉理解，调用后端 vision url）

**Otto 机器人工具**（`otto_controller.cc:~200`，20 个）：
- 运动：`walk_forward` `turn_left` `jump` `moonwalk`
- 动作：`swing` `bend` `shake_leg` `updown` `tiptoe_swing` `jitter` `ascending_turn` `crusaito` `flapping`
- 手臂：`hands_up` `hands_down` `hand_wave`
- 控制：`stop`
- 状态：`get_trims` `get_status` `battery.get_level`

> 每个工具注册时带 name/description/PropertyList(参数 schema)/callback。工具经 `tools/list` 分页上报后端，后端在 LLM 请求时合并进 prompt（`toZhipuTools` 转 function 格式）。

---

## 四、对话触发 LLM 工具调用的完整链路

```
用户说话
  │
  ▼
ESP32 VAD 上行音频 -> 后端 vadTick 检测语音开始/结束
  │  (vad_end_of_speech 或 timeout_force_end)
  ▼
triggerReply -> speakReply(ds, frames)
  │  1. ASR: speechWorkerClient.asrOpusFrames(frames) -> text
  │  2. sendStt(ds, text)
  │  3. sendTtsState("start")
  │  4. streamSpeakReply(ds, text, frames)
  ▼
streamSpeakReply (:870)
  │  - buildReplyTools: 后端工具(6) + MCP工具(20) = 26 个 ToolSpec
  │  - ToolExecutor = executeReplyTool (分发器)
  │  - chatService.streamSendMessageWithTools(..., onDelta, cancelled)
  ▼
ChatService.streamSendMessageWithTools (:267)
  │  - 构建 ChatContext(content, memorySummary, userMemoryProfile, recentMessages[最近10条])
  │  - llmGateway.streamChat(ctx, tools, executor, onDelta, cancelled)
  ▼
ZhipuLlmGateway.streamChat (:100)  ← 核心多轮循环
```

---

## 五、LLM 多轮 function calling 循环（`ZhipuLlmGateway.streamChat`）

```
buildChatMessages: [system, memorySummary, profile, 历史×10, systemHint(提醒/留言hint), user]
maxRounds = 3
for round in 0..maxRounds:
    发起流式请求 (stream=true, tools=26个function, tool_choice="auto", temperature=0.7)
    逐行读 SSE:
        delta.tool_calls  -> 累积 name + arguments(流式拼接)
        delta.content     -> onDelta.accept(text)  ──> 边生成边 TTS
    一轮结束:
        if 有 tool_call 且 round < maxRounds:
            messages += assistant(含 tool_calls)
            for 每个 tool_call:
                result = executor.execute(name, args)   ← 工具执行(后端/MCP)
                messages += {role:"tool", content:result, tool_call_id}
            continue  // 进入下一轮，LLM 拿到工具结果继续生成
        else:
            break
```

**关键点：**
- **流式 + 工具调用互斥**：当 LLM 输出 `tool_calls` 时，`hadToolCall=true`，文本 delta 不回调 `onDelta`（避免在工具未执行时就把半句话 TTS 出去）。
- **多轮上限 3**：LLM 最多连续调用 3 轮工具，防死循环。
- **工具失败容错**：`executor.execute` 抛异常时，`result = "工具调用失败: ..."`，仍作为 tool 消息回传 LLM，LLM 可据此生成回复。
- **流式 TTS**：`delta.content` 经 `onDelta -> SentenceSplitter.feed(delta)` 按句号切句，每句 `speakOneSentence -> sendTtsFramesStream(edge-tts 流式)` 边合成边下发设备。

---

## 六、工具执行分发（`executeReplyTool`，:480）

```
executeReplyTool(ds, name, args, userId, turnFrames)
  ├── 后端工具分支:
  │     create_reminder     -> reminderService.createFromTool
  │     list_reminders      -> reminderService.listAsTool
  │     cancel_reminder     -> reminderService.cancelAsTool
  │     play_due_reminders  -> playDueRemindersAndSpeak (语音朗读 + 返回确认提示)
  │     play_pending_messages -> playPendingMessagesAndSpeak
  │     send_voice_message_to_app -> voiceMessageService.fromDeviceTurn
  │
  └── 其余 -> callMcpTool(ds, name, args)   ← 设备 MCP 工具
```

---

## 七、设备 MCP 工具调用详细流程（后端 ⇄ 设备）

```
后端 callMcpTool (:538)                     ESP32
  │
  │  1. id = mc.nextId.getAndIncrement() (从 100 起)
  │  2. future = new CompletableFuture; mc.pending[id] = future
  │  3. sendMcp: {jsonrpc,id,method:"tools/call",params:{name,arguments}}
  │  ─────────────────────────────────────────>  WebSocket TextMessage
  │                                              ParseMessage(tools/call)
  │                                                -> DoToolCall(id, name, args, stackSize)
  │                                              查找工具 + 解析参数(校验必填/默认值)
  │                                              esp_pthread_set_cfg(stack=6144,prio=2)
  │                                              tool_call 线程:
  │                                                tool->Call(args)  (如 Otto QueueAction 入队)
  │                                                ReplyResult(id, returnValue)
  │                                                  或 ReplyError(id, msg)
  │  <─────────────────────────────────────────  {type:"mcp",payload:{id,result/error}}
  │  handleMcp:
  │    result -> mc.pending[id].complete(result)
  │    error  -> mc.pending[id].completeExceptionally(msg)
  │  4. result = future.get(15, SECONDS)   ← 超时 15s 抛 TimeoutException
  │  5. text = extractToolResultText(result)
  │  6. return text   ──> 回到 LLM 多轮循环(作为 role:tool 消息)
  ▼
```

**异步匹配机制：**
- 后端用 `CompletableFuture` + `pending` map（id -> future）实现请求-响应匹配
- id 从 100 开始递增（`AtomicInteger(100)`），1/2 保留给 initialize/tools-list
- 设备端工具在独立 `std::thread` 执行（`DoToolCall` detach），不阻塞 main task

---

## 八、设备端工具执行模型（`mcp_server.cc:DoToolCall`）

```cpp
// 工具回调在新线程执行，避免阻塞主线程
if (tool_call_thread_.joinable()) tool_call_thread_.detach();  // (已修复)避免 terminate
tool_call_thread_ = std::thread([...]{
    try { ReplyResult(id, tool->Call(arguments)); }
    catch (exception& e) { ReplyError(id, e.what()); }
});
tool_call_thread_.detach();
```

**Otto 动作工具的 fire-and-forget 模式（`otto_controller.cc`）：**
- `walk_forward` 等 callback 调用 `QueueAction` 把动作放入 `action_queue_`（容量 10）后**立即 return true**
- `ActionTask`（最高优先级线程）串行消费队列，调用 `otto_.Walk/Turn/...`（阻塞式舵机控制，内部 `vTaskDelay(5)` 让出 CPU）
- 所以后端收到的 `result=true` 仅表示"指令已入队"，不代表动作执行完成

---

## 九、流式 TTS 播放（LLM 输出 -> 设备出声）

```
LLM delta.content
  -> onDelta.accept(text)
  -> SentenceSplitter.feed(delta)        按句号(。！？；…\n)切句
  -> speakOneSentence(sentence)
       sendTtsState("sentence_start", sentence)
       sendTtsFramesStream(sentence)     调 speech-worker /tts/opus-stream 边合成边发
  -> 设备 OnIncomingAudio -> PushPacketToDecodeQueue -> 播放
```

- `sendTtsFramesStream` 流式 TTS：调用 speech-worker 的 `/internal/speech/tts/opus-stream`，逐行读 opus frame 下发设备（`FRAME_INTERVAL_MS=60ms` 间隔）
- 若流式失败且未发任何帧，回退到一次性 `ttsOpusFrames`

---

## 十、关键代码索引

| 关注点 | 文件:位置 |
|---|---|
| 后端 MCP 握手 | `XiaozhiWebSocketHandler.java:handleHello/sendMcpInitialize/sendMcpToolsList/registerMcpTools` |
| 后端 MCP 响应处理 | `XiaozhiWebSocketHandler.java:handleMcp` (:284) |
| 工具合并 | `XiaozhiWebSocketHandler.java:buildReplyTools` (:430) / `buildServerTools` (:443) / `collectTools` (:527) |
| 工具执行分发 | `XiaozhiWebSocketHandler.java:executeReplyTool` (:480) |
| MCP 工具调用 | `XiaozhiWebSocketHandler.java:callMcpTool` (:538) — `future.get(15s)` |
| LLM 流式+多轮 | `ZhipuLlmGateway.java:streamChat` (:100) — maxRounds=3 |
| 消息构建 | `ZhipuLlmGateway.java:buildChatMessages` (:400) — 历史10条 |
| 对话编排 | `ChatService.java:streamSendMessageWithTools` (:267) |
| 设备端 MCP 解析 | `esp32-main/main/mcp_server.cc:ParseMessage` |
| 设备端工具执行 | `esp32-main/main/mcp_server.cc:DoToolCall` |
| 通用工具注册 | `esp32-main/main/mcp_server.cc:AddCommonTools` |
| Otto 工具注册 | `esp32-main/main/boards/otto-robot/otto_controller.cc:~200` |
| 设备端消息回传 | `mcp_server.cc:ReplyResult` -> `Application::SendMcpMessage` -> `protocol.cc:SendMcpMessage` |

---

## 十一、已知问题与风险

1. **MCP 调用 15s 固定超时**：`callMcpTool` 的 `future.get(15, SECONDS)`。fire-and-forget 工具失败要等满 15s；真耗时工具可能不够。
2. **设备端 tool_call 线程崩溃不可见**：`DoToolCall` try-catch 只抓 C++ 异常；若线程因栈溢出/panic 崩溃，不会 ReplyError，后端只能等超时（日志表现为"完全无响应"）。
3. **`tool_call_thread_` 单一成员变量**：已修复（赋值前 detach），但本质脆弱，并发工具调用时旧线程状态仍可能干扰。
4. **Otto 动作队列无限阻塞风险**：已修复 `xQueueSend` 改 500ms 超时；但队列满时丢弃动作，LLM 仍收到 result=true（不感知丢弃）。
5. **prompt 过大拖慢首 token**：26 工具定义 + 10 条历史 + memorySummary/profile，是 LLM 延迟主因之一。
6. **工具结果文本回传**：MCP 工具返回的 `ReturnValue`（可能是 bool/string/json）经 `extractToolResultText` 转字符串喂给 LLM；后端工具直接返回文本。

---

## 十二、端到端时序（一次"向前走一步"）

```
t0  用户说完话
t1  VAD 静默/超时判定结束 -> triggerReply
t2  ASR 识别完成 (~400ms)
t3  stream_chat_start: LLM 流式请求发起 (带 26 工具)
t4  LLM 首 token -> 首句到句号 -> speakOneSentence -> TTS 流式首帧
t5  设备开始播放回复 (t4~t5 为 LLM首token+首句+TTS首帧)
    └─ 若 LLM 决定调用 walk_forward:
       t4a  callMcpTool 发 tools/call -> 设备 DoToolCall -> 入队 -> result=true (毫秒级)
       t4b  LLM 拿到 result 继续 next round 生成回复
t6  stream_chat_done
t7  设备播完 -> 回到 Listening
```

> 当前实测 t0->t5 约 6-12s（VAD 噪声超时 + LLM/TTS 延迟）。VAD 与 MCP 健壮性已优化，LLM/TTS 端到端 <1s 受云端架构限制。
