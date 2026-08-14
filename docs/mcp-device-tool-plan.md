# ESP32 设备 MCP 工具接入方案

## 1. 目标与范围

让后端充当 MCP broker，把设备端（esp32-main）暴露的 MCP 工具接入对话链路：

```
唤醒 → ASR → LLM(带设备工具) → 若需调工具则 tools/call 转发设备 → 结果回灌 LLM → 最终回复 → TTS
```

- 复用现有 ASR（speech-worker faster-whisper）、TTS（edge-tts opus）、LLM（智谱 glm-4-flash），不替换。
- 仅在「设备语音会话」中注入设备工具；小程序文字聊天不受影响。
- 本方案为独立设计稿，先评审再实现。

## 2. 参考实现机制（xiaozhi-server / device_mcp）

参考服务端把 MCP 分为三类工具源：`device_mcp`（工具跑在设备上）、`server_mcp`（工具跑在服务端子进程）、`mcp_endpoint`（HTTP 端点）。设备相关的是 `device_mcp`，流程如下：

**连接建立（helloHandle.py）**
- 收到设备 `hello`，读取 `features`。
- 若 `features.mcp == true`：为该连接创建 `MCPClient`，然后异步发送两条 JSON-RPC：
  - `id=1` `initialize`（含 `protocolVersion`、`capabilities.vision`、`clientInfo`）
  - `id=2` `tools/list`

**设备回传工具（textHandle.py → handle_mcp_message）**
- 设备发 `{"type":"mcp","payload":{jsonrpc}}`。
- `payload.result` + `id==1` → 初始化响应（serverInfo）。
- `payload.result` + `id==2` → 工具列表：逐个 `add_tool(name, description, inputSchema)`；支持 `nextCursor` 分页（8KB 一页）。
- 全部就绪后 `set_ready(true)`，刷新 `tool_manager` 缓存，把工具并入 LLM 可用函数列表。

**LLM 调用工具（mcp_handler.call_mcp_tool）**
- LLM 决定调用某设备工具 → 服务端发 `tools/call`（`id=自增`、`method=tools/call`、`params={name, arguments}`），包装成 `{"type":"mcp","payload":{jsonrpc}}` 发给设备。
- 用 `id` 注册一个 `asyncio.Future`，等待设备回 `{"result":{...}}`（同 id），超时 30s。
- 取 `result.content[0].text` 返回给 LLM 做二次生成。

**执行器（mcp_executor.DeviceMCPExecutor）**
- 实现 `ToolExecutor`：`get_tools()` 把设备工具转成 `ToolDefinition(DEVICE_MCP)`；`execute()` 调 `call_mcp_tool`，返回 `ActionResponse`（REQLLM 表示需要把结果再喂给 LLM）。

## 3. 设备端能力（esp32-main 固件）

- `McpServer` 单例（`mcp_server.cc`），在 `Application` 初始化协议前调用 `AddCommonTools()`（`application.cc:370`）。
- 内置通用工具：`self.get_device_status`、`self.audio_speaker.set_volume`、`self.screen.set_brightness`、`self.screen.set_theme`、`self.camera.take_photo`。
- 板级工具：各 board 文件注册（LED、灯控、红外、机器人等，如 `led_control.cc`、`lamp_controller.h`）。
- 工具 schema：`Property`（boolean/integer/string，可带 default、min/max）→ `inputSchema`。
- 收消息：`application.cc:451` 收到 `{"type":"mcp"}` → `McpServer::ParseMessage(payload)`，处理 `initialize`/`tools/list`/`tools/call`。
- 发消息：`protocol.cc:68` `SendMcpMessage` → `{"session_id":"...","type":"mcp","payload":<jsonrpc>}`。
- 工具列表分页：`max_payload_size=8000`，超出用 `nextCursor`（按 tool name 游标）。
- 协议版本 `2024-11-05`，JSON-RPC 2.0。

## 4. 现有后端差距

| 能力 | 参考服务端 | 当前 JiaoyouApp 后端 |
|---|---|---|
| hello 读 features.mcp | ✅ | ❌ hello 只回 audio_params |
| 发 initialize / tools/list | ✅ | ❌ |
| 解析 mcp payload / 注册工具 | ✅ | ❌ `mcp` 分支只回 ack |
| tools/call 转发 + id 关联 | ✅ | ❌ |
| LLM function-calling | ✅ | ❌ `ZhipuRequest` 只有 model+messages，无 tools |
| 工具结果回灌 LLM 多轮 | ✅ | ❌ chat() 单轮返回 text |

关键文件：
- `XiaozhiWebSocketHandler.java`（hello/mcp 分支、DeviceSession、chat()）
- `ZhipuLlmGateway.java` / `ZhipuRequest`（需扩展 tools 字段）
- `ChatService.java`（需支持「带工具的对话 + 工具调用循环」）

## 5. 方案设计

### 5.1 消息协议（沿用 JSON-RPC 2.0 over mcp）

服务端→设备（包在 `{"type":"mcp","session_id":...,"payload":<jsonrpc>}` 内）：
- `initialize`：`{jsonrpc,id:1,method:"initialize",params:{protocolVersion,capabilities,clientInfo}}`
- `tools/list`：`{jsonrpc,id:2,method:"tools/list",params?:{cursor}}`
- `tools/call`：`{jsonrpc,id:<n>,method:"tools/call",params:{name,arguments}}`

设备→服务端（同包装）：
- result：`{jsonrpc,id:<x>,result:{...}}`
- error：`{jsonrpc,id:<x>,error:{message}}`

### 5.2 数据结构（Java）

```java
// 每个 DeviceSession 持有：
McpClient mcpClient;   // 工具表 + 待响应 Future 映射
boolean mcpReady;

class McpTool {
  String name;            // sanitized（点号→下划线）
  String originalName;    // 设备原始名，调用时还原
  String description;
  Map<String,Object> inputSchema;  // {type,properties,required}
}

class McpClient {
  Map<String,McpTool> tools = new ConcurrentHashMap<>();
  Map<Integer,CompletableFuture<Map<String,Object>>> pending = new ConcurrentHashMap<>();
  AtomicInteger nextId = new AtomicInteger(100);  // 设备端用 1/2，调用从 100 起
  volatile boolean ready;
}
```

### 5.3 接入流程

**A. 连接建立（hello）**
1. `handleTextMessage` 收到 `hello`：读取 `features.mcp`。
2. 若支持：`ds.mcpClient = new McpClient()`，异步（提交 worker 线程）发 `initialize` + `tools/list`。
3. 回 hello（含 audio_params）。

**B. 收 mcp 消息**
1. `mcp` 分支：取 `payload`，按 `id`/`method`/`result`/`error` 分发。
2. `id==1` result → 记 serverInfo（仅日志）。
3. `id==2` result → 遍历 `tools` 注册到 `ds.mcpClient.tools`；若有 `nextCursor` 续发 `tools/list`；否则 `ready=true`。
4. `id in pending` → `pending.get(id).complete(result)`。
5. `error` + `id in pending` → `completeExceptionally`。

**C. 对话时注入工具**
1. 设备语音 ASR 得到 text。
2. 调用新增的 `chatWithTools(ds, text)`：把 `ds.mcpClient` 的工具转成智谱 `tools` 数组，随 LLM 请求发出。
3. LLM 返回：
   - 直接文本 → 走 TTS（与现在一致）。
   - `tool_calls` → 逐个执行（见 D），把 `tool` 角色结果追加进 messages，再请求 LLM，直到无 tool_calls 或达上限（建议 3 轮）。

**D. 执行工具调用**
1. `callMcpTool(ds, name, arguments)`：`id=nextId`，注册 `CompletableFuture`（超时 15s），发 `tools/call`。
2. 等 B-4 回填结果，取 `result.content[0].text`。
3. 超时/错误 → 返回错误文本给 LLM（让其向用户说明）。
4. 整个执行在 `ds.worker` 单线程上，避免与 TTS 帧发送竞争。

### 5.4 LLM function-calling 改造

`ZhipuLlmGateway`：
- `ZhipuRequest` 增 `tools`（List）、`tool_choice`（"auto"）字段；`ZhipuMessage` 增 `tool_calls`、`tool_call_id`、`role` 支持 `"tool"`。
- 新增方法 `chatWithTools(context, tools)`：返回结构含 `content` 与 `toolCalls`。
- glm-4-flash 原生支持 function calling，无需换模型。
- 仅 device 会话传 tools；小程序会话走原 `chat()`。

### 5.5 并发与生命周期
- MCP 状态全部挂在 `DeviceSession`，连接关闭即随 `ds.shutdown()` 释放。
- `pending` Future 在连接关闭时统一 `cancel`，防泄漏。
- 工具调用串行（worker 单线程），避免设备端并发执行问题。
- `tts start/stop` 与工具调用互斥：工具调用期间设备处于 listening，调完拿到回复再 `tts start`。

## 6. 实施阶段（建议顺序）

1. **MCP 发现与注册**：hello 读 features → 发 initialize/tools/list → 解析注册工具 → 日志打印工具名。（可独立验证：看日志出现工具列表）
2. **LLM function-calling 能力**：扩展 ZhipuRequest/Response 支持 tools/tool_calls；小程序侧先不动。
3. **工具调用转发**：`callMcpTool` + id 关联 + 超时；先用一个工具（如 set_volume）端到端验证。
4. **对话循环**：`chatWithTools` 多轮（tool_calls → 执行 → 回灌 → 最终回复 → TTS）。
5. **打磨**：工具名 sanitize、错误兜底、超时文案、分页 nextCursor、可选 vision 工具。

## 7. 关键决策点

- **工具调用超时**：建议 15s（设备执行如拍照可能慢）。
- **多轮上限**：建议 3 轮，防死循环。
- **工具结果是否 TTS**：不直接播报原始结果，回灌 LLM 生成自然语言再 TTS（与参考 REQLLM 一致）。
- **是否接入 server_mcp / mcp_endpoint**：本期只做 device_mcp；后两者后续按需扩展。
- **vision（拍照）工具**：需服务端配 vision URL + token（参考 initialize 里传 capabilities.vision），本期可先跳过。