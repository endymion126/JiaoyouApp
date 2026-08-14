# MCP 调用失败解决方案：多次聊天后工具调用困难

> 配套文档：[mcp-call-failure-analysis.md](./mcp-call-failure-analysis.md)
> 制定时间：2026-07-14
> 目标：解决"多次聊天后 MCP 设备工具调用困难"的问题

---

## 一、解决方案总览

按 **投入产出比** 从高到低排列，分为三个优先级：

| 优先级 | 方案 | 预期效果 | 改动范围 |
|---|---|---|---|
| P0 | 升级模型至 glm-4 | 根治工具调用能力不足 | 配置项 |
| P0 | System Prompt 增加工具使用引导 | 立即改善模型工具调用意愿 | 1处代码 |
| P0 | 修复 saveMessageAsync 竞态 | 消除重复消息 | 1处代码 |
| P1 | 按需加载工具（动态工具集） | 减少 ~50% 工具 token 开销 | 中等改动 |
| P1 | 记忆摘要硬截断 | 防止摘要无限膨胀 | 1处代码 |
| P1 | 历史消息 token 预算管理 | 控制上下文总长度 | 中等改动 |
| P2 | 精简设备上下文 hint | 减少冗余指令 | 1处代码 |
| P2 | 工具调用历史持久化 | 形成工具使用记忆 | 较大改动 |
| P2 | 设置 max_tokens | 规范化输出预算 | 1处代码 |

---

## 二、P0 方案（立即实施，效果最显著）

### 2.1 升级 LLM 模型至 glm-4

**问题**：`glm-4-flash` 的 function calling 能力在长上下文中严重退化。

**方案**：将设备对话流的模型升级为 `glm-4`（完整版），或至少使用 `glm-4-air`（介于 flash 和 4 之间）。

```yaml
# application.yml
llm:
  zhipu:
    model: ${ZHIPU_MODEL:glm-4}   # 从 glm-4-flash 改为 glm-4
```

**进阶方案**：区分对话模型和工具调用模型。情绪对话用 flash（省成本），涉及工具调用时用 glm-4。

```java
// ZhipuLlmGateway - 增加工具专用模型
@Value("${llm.zhipu.tool-model:glm-4}")
private String toolModel;

// streamChat 中根据 hasTools 选择模型
String useModel = hasTools ? toolModel : model;
request.setModel(useModel);
```

**预期效果**：glm-4 的 function calling 能力显著强于 flash，在长上下文中仍能可靠触发工具调用。

**成本影响**：glm-4 比 flash 贵约 10-20 倍，但设备对话频率不高，整体成本可控。可先用 glm-4-air 测试。

---

### 2.2 System Prompt 增加工具使用引导

**问题**：当前 system prompt 完全没有告知 LLM 它具备设备控制能力。

**方案**：在 `buildChatMessages` 的角色定义中增加工具使用引导。

**修改文件**：`ZhipuLlmGateway.java:buildChatMessages()` (:408)

```java
// 修改前
messages.add(new ZhipuMessage("system",
    "你是小晴，一个温暖、有边界的情绪陪伴伙伴。回复要简短、自然、有陪伴感。"
    + "不要诊断，不要用药建议，不要贴标签。"
    + "回复必须是纯文字，禁止使用任何表情符号、emoji、颜文字。"));

// 修改后
messages.add(new ZhipuMessage("system",
    "你是小晴，一个温暖、有边界的情绪陪伴伙伴，同时也是一个智能机器人的控制助手。"
    + "回复要简短、自然、有陪伴感。不要诊断，不要用药建议，不要贴标签。"
    + "回复必须是纯文字，禁止使用任何表情符号、emoji、颜文字。"
    + "你拥有多种工具能力：当用户请求控制机器人动作（走路、转身、跳跃、挥手等）、"
    + "调节设备（音量、亮度、主题）、拍照、管理提醒或播放留言时，"
    + "必须调用对应工具执行，而不是只用文字回复。"
    + "工具调用结果会自动返回给你，请根据结果简短回应。"));
```

**进阶方案**：当 `hasTools` 为 true 时，动态构建更详细的工具引导：

```java
private String buildSystemPrompt(boolean hasTools) {
    StringBuilder sb = new StringBuilder();
    sb.append("你是小晴，一个温暖、有边界的情绪陪伴伙伴，同时也是一个智能机器人的控制助手。");
    sb.append("回复要简短、自然、有陪伴感。不要诊断，不要用药建议，不要贴标签。");
    sb.append("回复必须是纯文字，禁止使用任何表情符号、emoji、颜文字。");
    if (hasTools) {
        sb.append("你可以通过工具控制物理设备和管理功能。");
        sb.append("当用户的意图涉及设备控制、动作执行、提醒管理或消息播放时，");
        sb.append("必须调用对应工具，不要仅用文字描述你能做什么。");
        sb.append("调用工具后，根据返回结果用一句话简短确认。");
    }
    return sb.toString();
}
```

**预期效果**：模型明确知道"我有工具可用"和"什么时候该用"，显著提高工具调用触发率。

---

### 2.3 修复 saveMessageAsync 竞态条件

**问题**：异步保存用户消息可能导致当前消息在 Prompt 中出现两次。

**方案**：将用户消息保存改为同步，或在读取历史时排除当前消息。

**修改文件**：`ChatService.java:streamSendMessageWithTools()` (:290)

```java
// 修改前
Instant now = Instant.now();
chatPersistenceService.saveMessageAsync(session.getId(), session.getUserId(), "USER", content, null, null, now);
// ...
ChatContext ctx = new ChatContext(content, session.getMemorySummary(),
    userMemoryService.buildMemoryProfile(session.getUserId()), recentContextMessages(session.getId()));

// 修改后：改用同步保存，确保写入完成后再读取历史
Instant now = Instant.now();
chatPersistenceService.saveMessage(session.getId(), session.getUserId(), "USER", content, null, null, now);
// 同步保存完成后，recentContextMessages 会包含当前消息，
// 因此 buildChatMessages 不应再重复添加 userMessage
ChatContext ctx = new ChatContext(content, session.getMemorySummary(),
    userMemoryService.buildMemoryProfile(session.getUserId()), recentContextMessages(session.getId()));
```

同时修改 `buildChatMessages` 避免重复添加：

```java
// ZhipuLlmGateway.buildChatMessages()
// 修改前：总是添加当前 userMessage
messages.add(new ZhipuMessage("user", context != null ? context.getUserMessage() : ""));

// 修改后：如果 recentMessages 已包含当前消息（最后一条），则不再重复添加
boolean alreadyIncluded = false;
if (context != null && context.getRecentMessages() != null && !context.getRecentMessages().isEmpty()) {
    ConversationMessage last = context.getRecentMessages().get(context.getRecentMessages().size() - 1);
    alreadyIncluded = "USER".equalsIgnoreCase(last.getRole())
        && context.getUserMessage() != null
        && context.getUserMessage().equals(last.getContent());
}
if (!alreadyIncluded) {
    messages.add(new ZhipuMessage("user", context != null ? context.getUserMessage() : ""));
}
```

**或者更简单的方案**：保持异步保存，但在 `recentContextMessages` 中排除最后一条（如果它是当前用户消息）：

```java
private List<ConversationMessage> recentContextMessages(Long sessionId) {
    List<ChatMessageEntity> recentMessages = messageRepository.findTop10BySessionIdOrderByCreatedAtDesc(sessionId);
    Collections.sort(recentMessages, Comparator.comparing(ChatMessageEntity::getCreatedAt));
    List<ConversationMessage> context = new ArrayList<>();
    for (int i = 0; i < recentMessages.size(); i++) {
        ChatMessageEntity message = recentMessages.get(i);
        // 跳过最后一条 ASSISTANT 之后可能未配对的 USER（防止半截对话）
        context.add(new ConversationMessage(message.getRole(), message.getContent()));
    }
    return context;
}
```

> **推荐方案**：将 `saveMessageAsync` 改为同步 `saveMessage`，并在 `buildChatMessages` 中添加去重逻辑。这是最彻底的修复。

**预期效果**：消除 Prompt 中重复的用户消息，减少上下文混乱。

---

## 三、P1 方案（中期实施，系统性优化）

### 3.1 按需加载工具（动态工具集）

**问题**：每次请求都发送全部 26 个工具，其中大部分在当前对话场景中不需要。

**方案**：根据用户消息意图动态选择工具子集。

**修改文件**：`XiaozhiWebSocketHandler.java:buildReplyTools()` (:434)

```java
private List<ToolSpec> buildReplyTools(DeviceSession ds, Long userId, List<byte[]> turnFrames, String userText) {
    List<ToolSpec> tools = new ArrayList<>();

    // 1. 后端工具：始终包含提醒/留言类（因为随时可能需要）
    if (userId != null) {
        tools.addAll(buildServerTools(userId, ds.device.getDeviceId(), turnFrames));
    }

    // 2. MCP 工具：根据用户消息意图筛选
    List<ToolSpec> mcp = collectTools(ds);
    if (mcp != null && !mcp.isEmpty()) {
        String lowerText = userText != null ? userText.toLowerCase() : "";

        // 关键词匹配：用户提到设备控制相关词时加载对应工具
        boolean needMotionTools = containsAny(lowerText,
            "走", "跑", "动", "跳", "转", "挥手", "摇摆", "弯", "蹲", "停", "机器人", "otto");
        boolean needDeviceTools = containsAny(lowerText,
            "音量", "亮度", "屏幕", "主题", "拍照", "照片", "相机", "状态", "电池", "设备");
        boolean needAllTools = containsAny(lowerText,
            "你能做什么", "什么功能", "有哪些", "工具", "功能");

        if (needAllTools || (needMotionTools && needDeviceTools)) {
            tools.addAll(mcp);  // 加载全部
        } else if (needMotionTools) {
            tools.addAll(filterMotionTools(mcp));
        } else if (needDeviceTools) {
            tools.addAll(filterDeviceTools(mcp));
        }
        // 如果都不匹配，不加载 MCP 工具（纯情绪对话时减少干扰）
    }

    return tools;
}

private boolean containsAny(String text, String... keywords) {
    for (String kw : keywords) {
        if (text.contains(kw)) return true;
    }
    return false;
}
```

**进阶方案**：用轻量级意图分类（关键词规则 或 一个快速的 LLM 分类调用）来决定工具子集。

**预期效果**：
- 纯情绪对话时：只发送 6 个后端工具（~800 tokens），减少 ~75% 工具开销
- 设备控制时：发送相关工具子集（~10个，~2000 tokens）
- 总 Prompt token 下降 30-50%，模型对工具的注意力更集中

**注意事项**：关键词匹配可能遗漏隐式意图。建议设置一个"fallback 全量加载"的阈值，如用户消息中包含"帮我"、"控制"等泛化词时加载全部。

---

### 3.2 记忆摘要硬截断

**问题**：memorySummary 可能无限增长。

**方案**：在注入 Prompt 前对摘要做硬截断。

**修改文件**：`ZhipuLlmGateway.java:buildChatMessages()` (:408)

```java
// 修改前
if (context != null && StringUtils.hasText(context.getMemorySummary())) {
    messages.add(new ZhipuMessage("system",
        "这是当前会话摘要，用于理解上下文，不要直接复述：" + context.getMemorySummary()));
}

// 修改后：硬截断到 200 字
if (context != null && StringUtils.hasText(context.getMemorySummary())) {
    String summary = context.getMemorySummary();
    if (summary.length() > 200) {
        summary = summary.substring(0, 200) + "...";
    }
    messages.add(new ZhipuMessage("system",
        "这是当前会话摘要，用于理解上下文，不要直接复述：" + summary));
}
```

同样对 `userMemoryProfile` 截断（当前已有 1200 字限制，可收紧到 800）：

```java
// UserMemoryService.buildMemoryProfile()
if (count >= 12 || builder.length() > 800) {  // 从 1200 降到 800
    break;
}
```

**预期效果**：控制系统消息总长度，为工具定义和历史消息留出更多"注意力空间"。

---

### 3.3 历史消息 Token 预算管理

**问题**：固定取最近 10 条消息，不考虑 token 总量。长消息可能导致上下文超限。

**方案**：实现基于 token 预算的历史消息截取。

**修改文件**：`ChatService.java:recentContextMessages()` (:310)

```java
private static final int MAX_HISTORY_TOKENS = 2000;  // 历史消息 token 上限
private static final int MAX_HISTORY_MESSAGES = 10;   // 消息条数上限

private List<ConversationMessage> recentContextMessages(Long sessionId) {
    List<ChatMessageEntity> recentMessages =
        messageRepository.findTop10BySessionIdOrderByCreatedAtDesc(sessionId);
    Collections.sort(recentMessages, Comparator.comparing(ChatMessageEntity::getCreatedAt));

    List<ConversationMessage> context = new ArrayList<>();
    int tokenBudget = MAX_HISTORY_TOKENS;
    // 从最新消息往前取，确保最近的上下文优先
    for (int i = recentMessages.size() - 1; i >= 0; i--) {
        ChatMessageEntity message = recentMessages.get(i);
        String content = message.getContent();
        int tokens = estimateTokens(content);
        if (tokens > tokenBudget) {
            break;  // 超出预算，停止添加
        }
        tokenBudget -= tokens;
        context.add(0, new ConversationMessage(message.getRole(), content));  // 插入到头部保持顺序
    }
    return context;
}

// 简易 token 估算：中文字符约1.5 token/字，英文约0.75 token/词
private int estimateTokens(String text) {
    if (text == null) return 0;
    int chineseChars = 0;
    int otherChars = 0;
    for (char c : text.toCharArray()) {
        if (c >= 0x4E00 && c <= 0x9FFF) {
            chineseChars++;
        } else {
            otherChars++;
        }
    }
    return (int) (chineseChars * 1.5 + otherChars * 0.4);
}
```

**预期效果**：历史消息 token 总量受控，确保"历史 + 工具定义 + 摘要"总 Prompt 不超过模型的舒适工作区间。

---

### 3.4 持久化工具调用结果到历史

**问题**：工具调用记录不持久化，模型无法从历史中学习"用户喜欢用工具"的模式。

**方案**：在工具调用成功后，将工具调用摘要存入对话历史。

**修改文件**：`XiaozhiWebSocketHandler.java:streamSpeakReply()` 或 `ChatService.java:streamSendMessageWithTools()`

```java
// 在 streamSendMessageWithTools 中，工具执行后记录摘要
// 方案A：在 ASSISTANT 回复中追加工具使用标记
String toolSummary = extractToolSummary(result);  // 如 "[已调用 walk_forward 执行行走]"
chatPersistenceService.saveMessageAsync(session.getId(), session.getUserId(), "ASSISTANT",
    reply + (toolSummary.isEmpty() ? "" : "\n" + toolSummary),
    result.getAvatarState(), joinTags(result.getEmotionTags()), Instant.now());

// 方案B：单独存储为 SYSTEM 角色消息（不影响用户可见的历史）
// 需要在 ChatMessageEntity 中增加 message_type 字段区分
```

**更简单的方案**：在 LLM 的 tool result 消息中，确保结果文本包含足够的上下文，让模型在当轮多轮循环中能正确理解。当前实现已做到这点，主要是跨轮次记忆缺失。

**预期效果**：模型在后续对话中能看到"用户之前成功使用过设备控制"的模式，更容易触发工具调用。

---

## 四、P2 方案（长期优化，锦上添花）

### 4.1 精简设备上下文 hint

**问题**：systemHint 过于冗长，与工具定义功能重叠。

**方案**：精简为简洁的上下文提示，依赖工具描述和 system prompt 引导来处理意图判断。

**修改文件**：`XiaozhiWebSocketHandler.java:streamSpeakReply()` (:930)

```java
// 修改前：大段文字描述意图判断规则
hintBuilder.append("[设备上下文] 当前用户有" + unplayedReminders.size()
    + "条已到点的提醒尚未播报。意图判断：只要用户本回合想听、播报、播放、读或看一下提醒..."
    + "就必须调用 play_due_reminders 工具...禁止自己概括或回答没有提醒..."
    + "只有用户明确表示不用播报或在聊完全无关的话题时才不调用。");

// 修改后：简洁状态 + 工具名
hintBuilder.append("[设备状态] 有 " + unplayedReminders.size()
    + " 条待播报提醒（可用 play_due_reminders 播报）。");
```

**预期效果**：减少 ~200 tokens 系统消息，工具描述本身已包含使用场景说明。

---

### 4.2 设置 max_tokens

**问题**：请求未设置 max_tokens。

**方案**：在 ZhipuRequest 中增加 max_tokens 字段。

**修改文件**：`ZhipuLlmGateway.java`

```java
public static class ZhipuRequest {
    // ... 现有字段 ...
    @JsonProperty("max_tokens")
    private Integer maxTokens;
    public Integer getMaxTokens() { return maxTokens; }
    public void setMaxTokens(Integer maxTokens) { this.maxTokens = maxTokens; }
}

// streamChat / chatWithToolLoop 中设置
request.setMaxTokens(1024);  // 情绪陪伴回复不需要太长
```

**预期效果**：规范化输出长度，避免模型生成过长回复挤占后续处理时间。

---

### 4.3 保留工具原始命名

**问题**：`sanitizeToolName` 将 `.` 替换为 `_`，损失语义层级。

**方案**：GLM API 实际上支持包含 `.` 的函数名。检查是否真的需要 sanitize。

```java
// 如果 GLM API 支持 . 字符，可以保留原始名称
private String sanitizeToolName(String name) {
    if (name == null) return "";
    // 仅替换可能导致 JSON 问题的字符，保留 .
    return name.replace("-", "_");
}
```

**注意**：需先验证 GLM API 对函数名中 `.` 的兼容性。如果不行则保持现状。

---

## 五、实施路线图

### 第一阶段（1-2小时，立即见效）

1. ✅ **升级模型**：`application.yml` 中 `glm-4-flash` -> `glm-4`（或 `glm-4-air`）
2. ✅ **System Prompt 增加工具引导**：修改 `buildChatMessages` 的角色定义
3. ✅ **修复竞态**：`saveMessageAsync` -> `saveMessage` + `buildChatMessages` 去重

### 第二阶段（半天，系统性优化）

4. ✅ **记忆摘要硬截断**：`buildChatMessages` 中限制 200 字
5. ✅ **精简 systemHint**：缩短设备上下文提示
6. ✅ **设置 max_tokens**：ZhipuRequest 增加字段

### 第三阶段（1-2天，深度优化）

7. ✅ **按需加载工具**：关键词匹配动态选择工具子集
8. ✅ **Token 预算管理**：历史消息按 token 预算截取
9. ✅ **工具调用历史持久化**：记录工具使用模式

---

## 六、验证方法

### 6.1 日志验证

启用 `DEBUG` 级别日志（已在 application.yml 中配置），关注以下日志：

```
[LLM_DEBUG] round=0 model=glm-4 messages=15 tools=26
[LLM_DEBUG] round=0 LLM requested 1 tool_calls
[LLM_DEBUG] tool_call name=self_otto_walk_forward args={"steps":3,"speed":1000}
[MCP_DEBUG] call id=100 tool=self.otto.walk_forward args=...
xiaozhi_mcp_call_done sid=... id=100 result=true
```

- 如果 `tools=26` 但 `LLM requested 0 tool_calls`，说明模型未触发工具调用
- 如果 `tools` 数量减少（按需加载生效），观察工具调用率是否提升

### 6.2 测试场景

| 场景 | 预期行为 |
|---|---|
| 首轮对话："让机器人走两步" | 调用 `walk_forward` 工具 |
| 10轮情绪对话后："让机器人走两步" | 仍应调用 `walk_forward` 工具 |
| 10轮情绪对话后："拍张照片" | 调用 `take_photo` 工具 |
| 5轮情绪对话后："帮我设个提醒" | 调用 `create_reminder` 工具 |
| 纯情绪倾诉："今天好累" | 不调用工具，正常情绪回复 |

### 6.3 A/B 对比

- **A 组**：保持 `glm-4-flash` + 当前 prompt
- **B 组**：升级 `glm-4` + 改进 prompt
- 在相同对话序列下对比工具调用触发率

---

## 七、方案优先级决策矩阵

```
                    效果
              低         中         高
         ┌─────────┬─────────┬─────────┐
    低   │         │ max_tok │ 精简hint│
         ├─────────┼─────────┼─────────┤
成本  中 │         │ 摘要截断│ 竞态修复│
         ├─────────┼─────────┼─────────┤
    高   │工具历史 │按需加载 │ 升级模型│
         │持久化   │工具集   │+Prompt  │
         └─────────┴─────────┴─────────┘
```

**推荐组合**：升级模型 + Prompt 引导 + 竞态修复（P0 三件套）即可解决 80% 的问题。如需进一步优化，再加入按需加载和 token 预算管理。
