# MCP 调用失败分析：多次聊天后工具调用困难

> 分析时间：2026-07-14
> 分析对象：JiaoyouApp（小晴情绪陪伴机器人，ESP32 + Spring Boot 后端 + 智谱 GLM-4-Flash）
> 问题现象：设备端多次语音聊天后，LLM 越来越难以触发 MCP 工具调用（设备控制类工具），表现为"叫不动"、"不响应设备控制指令"

---

## 一、结论摘要

**根因是 LLM Prompt 上下文膨胀导致 glm-4-flash 模型工具调用能力退化，不是 MCP 协议或网络连接问题。**

随着对话轮次增多，发送给 LLM 的 Prompt 包含：累积增长的记忆摘要 + 用户画像 + 10 条历史消息 + 冗长的设备上下文提示 + 26 个工具定义 + 当前消息。glm-4-flash 作为轻量模型，在长上下文中对工具定义的注意力被"稀释"，倾向于生成纯文本情绪回复而非调用工具。

---

## 二、完整调用链路回顾

### 2.1 一次设备语音交互的流程

```
用户说话
  → ESP32 VAD 检测语音结束
  → 后端 ASR 识别文字
  → ChatService.streamSendMessageWithTools()
    → saveMessageAsync(USER 消息存库)          ← 注意：异步，可能竞态
    → recentContextMessages(取最近10条历史)      ← 从 DB 读取
    → buildChatMessages(构建完整 Prompt)         ← 包含 system + summary + profile + history + hint + tools
    → ZhipuLlmGateway.streamChat(ctx, tools, executor, ...)
      → 循环最多3轮(round 0~3)
        → 每轮把 assistant(tool_calls) + tool(结果) 追加到 messages
        → LLM 决定是否继续调用工具
    → 最终回复文本存库(ASSISTANT)
    → refreshSummaryAsync(每5条消息触发摘要更新)
```

### 2.2 Prompt 的完整构成（buildChatMessages）

每轮 LLM 请求的 messages 数组按以下顺序构建：

| # | 角色 | 内容 | 来源 | 增长趋势 |
|---|---|---|---|---|
| 1 | system | 角色定义："你是小晴，一个温暖、有边界的情绪陪伴伙伴..." | 硬编码 | 固定 |
| 2 | system | "这是当前会话摘要..." + memorySummary | DB session 字段 | **随对话增长** |
| 3 | system | "这是这位用户的长期陪伴画像..." + userMemoryProfile | DB memory 表 | **随对话增长**(上限12条/1200字) |
| 4~13 | user/assistant | 最近10条历史消息(交替) | DB chat_message 表 | **随对话增长** |
| 14 | system | 设备上下文提示(有未播报提醒/留言时) | 运行时检测 | **条件增长** |
| 15 | user | 当前用户消息 | ASR 识别结果 | 每轮变化 |

**额外附加**：`tools` 参数包含 26 个工具定义（6 后端 + 20 设备MCP），约 3000-5000 tokens 常量开销。

---

## 三、根因分析（按影响程度排序）

### 3.1 【主因】上下文膨胀导致 glm-4-flash 工具注意力退化

**模型限制**：
- 当前使用 `glm-4-flash`（智谱免费/低成本模型），其 function calling 能力弱于 `glm-4`（完整版）
- flash 模型在长上下文中对 `tools` 参数的注意力会显著下降
- 当对话历史充满情绪倾诉内容时，模型的"先验"偏向生成共情文本，而非调用工具

**量化分析**：

随着对话进行，一个典型的 Prompt 构成：

| 组件 | Token 估算（第1轮） | Token 估算（第10轮） | Token 估算（第20轮） |
|---|---|---|---|
| System 角色定义 | ~50 | ~50 | ~50 |
| 会话摘要 memorySummary | 0（空） | ~150（1-2次摘要） | ~300+（累积合并，可能超200字） |
| 用户画像 profile | 0 | ~200 | ~600（12条记忆满载） |
| 10条历史消息 | 0 | ~800 | ~1500（长情绪倾诉） |
| 设备上下文 hint | 0 | ~200 | ~200 |
| **26个工具定义** | **~4000** | **~4000** | **~4000** |
| 当前消息 | ~30 | ~30 | ~30 |
| **总计** | **~4080** | **~5430** | **~6680+** |

> 注：glm-4-flash 上下文窗口虽支持 128K，但 **有效工具调用注意力** 在 prompt 超过 ~4K tokens 后开始明显下降，尤其在工具定义被大量对话历史"淹没"时。

**关键证据**：
- 代码 `buildChatMessages()` 中工具定义通过 `tools` 参数传递，与对话历史在同一个请求中
- 历史消息是情绪倾诉内容（长段落），占据大量注意力
- 模型的 system prompt 完全没有提及"你具备设备控制能力"，导致模型默认行为是纯对话

### 3.2 【次因】26 个工具定义的常量开销过大

每次请求都发送全部 26 个工具：

**后端工具（6个）**：
- `create_reminder` / `list_reminders` / `cancel_reminder`
- `play_due_reminders` / `play_pending_messages`
- `send_voice_message_to_app`

**设备 MCP 工具（20个）**：
- 通用：`self.get_device_status` / `self.audio_speaker.set_volume` / `self.screen.set_brightness` / `self.screen.set_theme` / `self.camera.take_photo`
- Otto 机器人（15个）：`walk_forward` / `turn_left` / `jump` / `swing` / `moonwalk` / `bend` / `shake_leg` / `updown` / `tiptoe_swing` / `jitter` / `ascending_turn` / `crusaito` / `flapping` / `hands_up` / `hands_down` / `hand_wave` / `stop` / `get_trims` / `get_status` / `battery.get_level`

**问题**：
- 每个工具包含 name + description + inputSchema（参数、类型、范围、默认值）
- Otto 工具描述特别冗长，如 `walk_forward` 的描述包含 steps/speed/direction/arm_swing 四个参数的详细说明
- 这 ~4000 tokens 工具定义在每次请求中都存在，但在长对话中被模型"忽略"
- **没有按需加载**：即使用户只聊情绪，也会发送全部 20 个机器人控制工具

### 3.3 【次因】记忆摘要无硬性长度限制

```java
// ChatService.refreshMemorySummaryIfNeeded()
String summary = llmGateway.summarize(new SummaryContext(session.getMemorySummary(), messagesToSummarize));
session.setMemorySummary(summary);
```

- 摘要每 5 条消息触发一次合并更新
- LLM prompt 要求"控制在200字以内"，但 **没有代码层面的硬截断**
- glm-4-flash 可能不遵守 200 字限制，导致摘要逐次膨胀
- 摘要作为 system 消息注入，占用上下文且与工具定义争夺注意力

### 3.4 【次因】saveMessageAsync 竞态导致重复消息

```java
// ChatService.streamSendMessageWithTools()
chatPersistenceService.saveMessageAsync(session.getId(), session.getUserId(), "USER", content, null, null, now);
// ↑ @Async 异步保存，可能还没写完

ChatContext ctx = new ChatContext(content, ...,
    recentContextMessages(session.getId()));  // ← 立即读取最近10条
```

- `saveMessageAsync` 标注了 `@Async`，在独立线程执行
- `recentContextMessages` 紧随其后同步执行
- **竞态**：如果异步保存恰好在 `recentContextMessages` 查询前完成，当前用户消息会同时出现在：
  1. recentMessages 列表中（从 DB 读到）
  2. buildChatMessages 末尾的 `messages.add(new ZhipuMessage("user", context.getUserMessage()))`
- 结果是 **当前用户消息在 Prompt 中出现两次**，增加上下文混乱
- 这个问题是间歇性的，取决于线程调度时机

### 3.5 【次因】设备上下文提示过于冗长

```java
// XiaozhiWebSocketHandler.streamSpeakReply()
hintBuilder.append("[设备上下文] 当前用户有" + unplayedReminders.size() + "条已到点的提醒尚未播报。"
    + "意图判断：只要用户本回合想听、播报、播放、读或看一下提醒（例如播报提醒、读一下提醒..."
    + "就必须调用 play_due_reminders 工具朗读播报提醒详情，禁止自己概括或回答没有提醒；"
    + "只有用户明确表示不用播报或在聊完全无关的话题时才不调用。");
```

- 当有未播报提醒/留言时，注入大段文字到 system 消息
- 这段文字详细列举了各种触发词和调用规则
- 占用 ~200-400 tokens，且内容偏指令性，与工具定义功能重叠
- 在长对话中进一步压缩模型对 MCP 设备工具的注意力

### 3.6 【次因】System Prompt 缺少工具使用引导

当前 system prompt：
```
你是小晴，一个温暖、有边界的情绪陪伴伙伴。回复要简短、自然、有陪伴感。
不要诊断，不要用药建议，不要贴标签。回复必须是纯文字，禁止使用任何表情符号、emoji、颜文字。
```

- **完全没有提及设备控制能力**
- 模型不知道自己"可以控制机器人走路、拍照、调音量等"
- 在情绪对话上下文中，模型没有理由主动考虑工具调用
- 对比：后端工具（提醒/留言）有 systemHint 强制引导，但 MCP 设备工具没有任何引导

### 3.7 【次因】工具名称脱语义化

```java
// sanitizeToolName: self.otto.walk_forward → self_otto_walk_forward
private String sanitizeToolName(String name) {
    return name == null ? "" : name.replace(".", "_").replace("-", "_");
}
```

- 设备原始工具名 `self.otto.walk_forward` 被替换为 `self_otto_walk_forward`
- 点号分隔的命名空间语义丢失，对 LLM 理解工具层级关系有轻微影响
- 不影响功能正确性，但对模型工具选择有微小负面影响

### 3.8 【次因】未设置 max_tokens

```java
// ZhipuRequest 类没有 max_tokens 字段
public static class ZhipuRequest {
    private String model;
    private List<ZhipuMessage> messages;
    private double temperature;
    private List<ZhipuTool> tools;
    private String toolChoice;
    private Boolean stream;
    // 缺少 max_tokens
}
```

- 请求中未设置 `max_tokens`
- GLM API 会使用默认值，在 prompt 很长时可能压缩输出空间
- 更重要的是，缺少 max_tokens 意味着没有对 Prompt 总长度的预算管理

### 3.9 【次要】工具调用历史不持久化

- 在 `streamChat` 的多轮循环中，assistant(tool_calls) + tool(结果) 消息只存在于当前请求的内存中
- 回复完成后，**只将最终文本回复存入 DB**，不保存工具调用记录
- 下次对话加载历史时，模型看不到"上次成功调用过 walk_forward"的模式
- 无法形成"工具调用记忆"，每次都从零开始判断是否需要调用工具

---

## 四、问题触发条件与复现路径

### 典型复现场景：

1. 用户开始聊情绪话题（"今天好累"、"不想上班"等）
2. 连续 5-10 轮情绪对话，历史消息全是共情回复
3. memorySummary 开始累积（第5条触发摘要）
4. userMemoryProfile 开始填充
5. 用户突然说"让机器人走两步"或"拍张照片"
6. **LLM 不调用工具，而是用文字回复"好的，我理解你的心情..."**

### 触发条件总结：

| 条件 | 影响 |
|---|---|
| 对话超过 5 轮 | 摘要开始累积 |
| 对话超过 10 轮 | 历史消息窗口填满10条 |
| 历史消息为长情绪段落 | token 占用大 |
| 有未播报提醒/留言 | systemHint 注入额外 ~300 tokens |
| 用户突然切换到设备控制话题 | 上下文与工具调用意图不匹配 |

---

## 五、与协议/连接无关的验证依据

1. **MCP 协议本身是健康的**：设备连接后 `mcpClient.ready = true`，工具列表通过分页完整注册
2. **工具定义是完整的**：`collectTools(ds)` 在 `mcpClient.ready` 时返回全部工具
3. **MCP 调用通道是通的**：`callMcpTool` 的 `future.get(15, SECONDS)` 能正确匹配请求-响应
4. **问题出在 LLM 决策层**：模型"不想调"或"忘了能调"，而非"调不通"
5. **第一轮对话工具调用正常**：首次对话时上下文短，工具定义占比高，模型容易触发工具调用

---

## 六、相关代码索引

| 关注点 | 文件:行号 |
|---|---|
| Prompt 构建 | `ZhipuLlmGateway.java:buildChatMessages()` (:408) |
| 工具定义转换 | `ZhipuLlmGateway.java:toZhipuTools()` (:329) |
| 流式工具多轮循环 | `ZhipuLlmGateway.java:streamChat()` (:105) |
| 历史消息加载 | `ChatService.java:recentContextMessages()` (:310) |
| 异步保存竞态 | `ChatService.java:streamSendMessageWithTools()` (:290) |
| 摘要累积 | `ChatService.java:refreshMemorySummaryIfNeeded()` (:350) |
| 用户画像构建 | `UserMemoryService.java:buildMemoryProfile()` (:46) |
| 设备上下文注入 | `XiaozhiWebSocketHandler.java:streamSpeakReply()` (:930) |
| 工具合并 | `XiaozhiWebSocketHandler.java:buildReplyTools()` (:434) |
| MCP 工具调用 | `XiaozhiWebSocketHandler.java:callMcpTool()` (:546) |
| 工具名清洗 | `XiaozhiWebSocketHandler.java:sanitizeToolName()` (:609) |
| 模型配置 | `application.yml:43` → `glm-4-flash` |
