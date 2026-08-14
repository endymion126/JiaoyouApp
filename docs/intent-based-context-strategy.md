# 意图识别驱动的上下文策略方案

> 制定时间：2026-07-14
> 目标：在保持 MCP 工具调用高效率的同时，为情绪聊天场景恢复丰富的历史记忆上下文
> 前置条件：已完成 P0+P1 优化（system prompt 工具引导、竞态修复、摘要截断、token 预算、动态工具加载、历史只取最后1条）

---

## 一、问题背景

当前优化后，MCP 工具调用非常高效，但代价是历史上下文被压缩到只剩最后 1 条消息。这导致：

| 场景 | 当前表现 | 问题 |
|---|---|---|
| 用户说"让机器人走两步" | ✅ 立即调用工具 | 无问题 |
| 用户说"今天好累" | ⚠️ 只有当前消息+摘要 | 缺乏对话连贯性，模型不知道刚才聊了什么 |
| 用户说"就像我上次说的那样" | ❌ 完全无法理解 | 没有历史上下文，无法接续之前的话题 |
| 用户连续情绪倾诉多轮 | ⚠️ 每轮都是"从零开始" | 只有 memorySummary 提供粗粒度记忆，缺乏细节 |

**核心矛盾**：设备控制场景需要精简上下文（突出工具），情绪聊天场景需要丰富上下文（突出连贯性）。一刀切的"只取1条"策略无法同时满足两者。

---

## 二、方案总览

### 核心思路：意图识别 + 分流策略

```
用户消息
  │
  ▼
意图识别（关键词规则，零延迟）
  │
  ├── TASK（设备控制/任务执行）
  │     └── 精简上下文：最后1条消息 + 200字摘要 + 过滤后的工具
  │
  └── CHAT（情绪聊天/日常对话）
        └── 丰富上下文：最近6条消息 + 400字摘要 + 20条记忆画像 + 仅后端工具
```

### 两种意图的上下文对比

| 维度 | TASK 意图（当前已优化） | CHAT 意图（本方案新增） |
|---|---|---|
| 历史消息条数 | 1 条 | 6 条（token 预算 ≤1500） |
| 会话摘要截断 | 200 字 | 400 字 |
| 用户记忆画像 | 12 条 / 800 字 | 20 条 / 1000 字 |
| MCP 设备工具 | 按关键词过滤加载 | 不加载（纯聊天不需要） |
| 后端工具（提醒/留言） | 始终加载 | 始终加载 |
| 工具引导 system prompt | 保留 | 保留（防中途切换） |
| 预估总 Prompt | ~2K tokens | ~4K tokens |

---

## 三、意图识别设计

### 3.1 分类规则

采用**关键词规则**分类，零延迟，不额外调用 LLM：

```java
enum ConversationIntent {
  TASK,   // 设备控制/任务执行
  CHAT    // 情绪聊天/日常对话
}
```

**TASK 意图**（优先级更高，匹配任一即判定）：
- 设备控制词：走、跑、跳、转、摇、弯、蹲、停、机器人、动一、动两、拍照、照片、相机、音量、亮度、屏幕、主题、电池、状态、设备、控制、动作、跳舞、前进、后退、挥手、站、声音、大声、小声、otto、向前、向后、向左、向右
- 功能查询词：你能做什么、什么功能、有哪些功能、能力
- 提醒/留言词：提醒、留言、消息、播报（这些已有后端工具，归为 TASK）

**CHAT 意图**（默认）：
- 不包含上述任何关键词
- 典型场景：情绪倾诉、日常闲聊、情感支持、回忆往事

**混合意图处理**：如果消息同时包含情绪内容和设备控制词（如"今天好累，让机器人走两步"），判定为 **TASK**（设备控制优先），情绪部分由 memorySummary 补充。

### 3.2 实现方式

复用已有的 `filterMcpToolsByIntent` 关键词逻辑，抽取为统一的意图分类方法：

```java
// 新增：统一意图分类
private ConversationIntent classifyIntent(String userText) {
  if (userText == null || userText.trim().isEmpty()) {
    return ConversationIntent.CHAT;  // 空消息默认聊天
  }
  String text = userText.toLowerCase();
  // 复用已有关键词列表 + 新增提醒/留言关键词
  if (containsAny(text,
      "走", "跑", "跳", "转", "摇", "弯", "蹲", "停", "机器人", "动一", "动两", "动动",
      "拍照", "照片", "相机", "音量", "亮度", "屏幕", "主题", "电池", "状态", "设备",
      "控制", "动作", "跳舞", "前进", "后退", "挥手", "摆", "站", "声音", "大声", "小声",
      "走两", "走一", "动下", "转一", "跳一", "otto", "向前", "向后", "向左", "向右",
      "提醒", "留言", "消息", "播报",  // 新增：后端工具相关
      "你能做什么", "什么功能", "有哪些功能", "有什么功能", "能力")) {
    return ConversationIntent.TASK;
  }
  return ConversationIntent.CHAT;
}
```

**放置位置**：`XiaozhiWebSocketHandler`（设备流）和 `ChatService`（APP 流）各自调用，或抽取到公共工具类。

---

## 四、上下文构建策略

### 4.1 历史消息加载（recentContextMessages 改造）

当前方法固定取最后 1 条。改为根据意图动态调整：

```java
// ChatService.java
private List<ConversationMessage> recentContextMessages(Long sessionId, ConversationIntent intent) {
  int maxMessages = (intent == ConversationIntent.TASK) ? 1 : 6;
  int maxTokens   = (intent == ConversationIntent.TASK) ? 500 : 1500;

  List<ChatMessageEntity> recentMessages =
      messageRepository.findTop10BySessionIdOrderByCreatedAtDesc(sessionId);
  Collections.sort(recentMessages, Comparator.comparing(ChatMessageEntity::getCreatedAt));

  List<ConversationMessage> context = new ArrayList<>();
  int tokenBudget = maxTokens;
  for (int i = recentMessages.size() - 1; i >= 0 && context.size() < maxMessages; i--) {
    ChatMessageEntity message = recentMessages.get(i);
    int tokens = estimateTextTokens(message.getContent());
    if (context.size() >= 2 && tokens > tokenBudget) break;
    tokenBudget -= tokens;
    context.add(0, new ConversationMessage(message.getRole(), message.getContent()));
  }
  return context;
}
```

**效果**：
- TASK 意图：取最后 1 条（保持当前高效行为）
- CHAT 意图：取最后 6 条（约 3 轮对话），token 预算 1500

### 4.2 buildChatMessages 改造

`buildChatMessages` 需要知道意图，以决定：
- 历史消息取多少条（由 `recentContextMessages` 的返回值决定，已处理）
- 摘要截断长度（200 vs 400）
- 画像截断长度（800 vs 1000）

**方案**：在 `ChatContext` 中新增 `intent` 字段：

```java
// LlmGateway.ChatContext 新增字段
private String intent;  // "TASK" 或 "CHAT"，默认 null（兼容旧调用）

public String getIntent() { return intent; }
public void setIntent(String intent) { this.intent = intent; }
```

`buildChatMessages` 根据 `context.getIntent()` 调整截断长度：

```java
private List<ZhipuMessage> buildChatMessages(ChatContext context) {
  boolean isChatIntent = !"TASK".equals(context != null ? context.getIntent() : null);
  int summaryLimit  = isChatIntent ? 400 : 200;
  int profileLimit  = isChatIntent ? 1000 : 800;

  // ... system prompt（不变）...

  // 摘要：CHAT 意图放宽到 400 字
  if (context != null && StringUtils.hasText(context.getMemorySummary())) {
    String summary = context.getMemorySummary();
    if (summary.length() > summaryLimit) {
      summary = summary.substring(0, summaryLimit) + "...";
    }
    messages.add(new ZhipuMessage("system", "这是当前会话摘要...：" + summary));
  }

  // 画像：CHAT 意图放宽到 1000 字
  if (context != null && StringUtils.hasText(context.getUserMemoryProfile())) {
    String profile = context.getUserMemoryProfile();
    if (profile.length() > profileLimit) {
      profile = profile.substring(0, profileLimit) + "...";
    }
    messages.add(new ZhipuMessage("system", "这是这位用户的长期陪伴画像...：" + profile));
  }

  // 历史消息：由 recentContextMessages 已按意图控制条数
  // 此处逻辑不变：取 recentMessages 的最后一条（TASK）或全部（CHAT）
  // 但 CHAT 意图时应该遍历全部 recentMessages，TASK 意图时只取最后一条
  if (context != null && context.getRecentMessages() != null) {
    if (isChatIntent) {
      // CHAT：加入全部历史消息
      for (ConversationMessage item : context.getRecentMessages()) {
        if (item != null && StringUtils.hasText(item.getContent())) {
          messages.add(new ZhipuMessage(toZhipuRole(item.getRole()), item.getContent()));
        }
      }
    } else {
      // TASK：只取最后一条
      if (!context.getRecentMessages().isEmpty()) {
        ConversationMessage lastMsg = context.getRecentMessages().get(context.getRecentMessages().size() - 1);
        if (lastMsg != null && StringUtils.hasText(lastMsg.getContent())) {
          messages.add(new ZhipuMessage(toZhipuRole(lastMsg.getRole()), lastMsg.getContent()));
        }
      }
    }
  }

  // ... systemHint + 用户消息（去重逻辑不变）...
}
```

### 4.3 工具加载策略

`buildReplyTools` 已有 `filterMcpToolsByIntent`，改为直接使用意图分类结果：

```java
private List<ToolSpec> buildReplyTools(DeviceSession ds, Long userId, List<byte[]> turnFrames,
    String userText, ConversationIntent intent) {
  List<ToolSpec> tools = new ArrayList<>();
  if (userId != null) {
    tools.addAll(buildServerTools(userId, ds.device.getDeviceId(), turnFrames));
  }
  List<ToolSpec> mcp = collectTools(ds);
  if (mcp != null && !mcp.isEmpty()) {
    if (intent == ConversationIntent.TASK) {
      tools.addAll(mcp);  // TASK：加载全部 MCP 工具
    }
    // CHAT：不加载 MCP 工具，减少 token 干扰
  }
  return tools;
}
```

> 注意：`filterMcpToolsByIntent` 方法中的关键词逻辑被 `classifyIntent` 替代，可以移除或保留作为备用。

### 4.4 用户记忆画像增强

`UserMemoryService.buildMemoryProfile` 当前固定 12 条 / 1200 字。增加可选参数：

```java
public String buildMemoryProfile(Long userId) {
  return buildMemoryProfile(userId, 12, 1200);  // 默认（TASK）
}

public String buildMemoryProfile(Long userId, int maxCount, int maxLength) {
  // ... 现有逻辑，使用 maxCount 和 maxLength 替代硬编码值 ...
}
```

调用处：
- TASK 意图：`buildMemoryProfile(userId)` → 12 条 / 1200 字
- CHAT 意图：`buildMemoryProfile(userId, 20, 1000)` → 20 条 / 1000 字

---

## 五、调用链路改造

### 5.1 设备流（streamSpeakReply）

```
streamSpeakReply(ds, text, turnFrames)
  │
  ├── 1. classifyIntent(text) → ConversationIntent
  │
  ├── 2. buildReplyTools(ds, userId, turnFrames, text, intent)
  │      └── TASK: 后端工具 + 全部 MCP 工具
  │      └── CHAT: 后端工具 only
  │
  └── 3. chatService.streamSendMessageWithTools(userId, sessionId, text, tools, executor, ...)
         │
         ├── 3a. saveMessage(USER, text)  ← 同步保存
         ├── 3b. recentContextMessages(sessionId, intent)
         │      └── TASK: 取 1 条
         │      └── CHAT: 取 6 条 (token ≤1500)
         ├── 3c. buildMemoryProfile(userId, intent)
         │      └── TASK: 12 条
         │      └── CHAT: 20 条
         ├── 3d. ctx.setIntent(intent)
         └── 3e. llmGateway.streamChat(ctx, tools, executor, ...)
                └── buildChatMessages(ctx)
                       └── TASK: 1条历史 + 200字摘要 + 800字画像
                       └── CHAT: 6条历史 + 400字摘要 + 1000字画像
```

**关键改动**：`streamSendMessageWithTools` 需要接收 `intent` 参数（或自行分类），然后传递给 `recentContextMessages` 和 `ChatContext`。

### 5.2 APP 流（streamSendMessage）

APP 流没有 MCP 工具，但同样需要意图识别来控制历史消息条数：

```
streamSendMessage(userId, sessionId, content, ...)
  │
  ├── 1. classifyIntent(content) → ConversationIntent
  ├── 2. recentContextMessages(sessionId, intent)
  ├── 3. buildMemoryProfile(userId, intent)
  ├── 4. ctx.setIntent(intent)
  └── 5. llmGateway.streamChat(ctx, onDelta, cancelled)
```

---

## 六、记忆召回增强（可选进阶）

### 方案 A：被动召回（推荐，简单高效）

即上述方案——CHAT 意图时加载更多历史消息和记忆画像。无需额外 LLM 调用，零延迟。

**效果**：模型能看到最近 3 轮对话 + 20 条长期记忆 + 400 字会话摘要。

### 方案 B：主动召回（进阶，需额外开发）

在 CHAT 意图下，从用户消息中提取关键词，搜索记忆库找到最相关的记忆：

```java
// 新增：关键词记忆搜索
public List<UserMemoryEntity> searchRelevantMemories(Long userId, String userText) {
  List<UserMemoryEntity> all = memoryRepository.findByUserIdAndStatusOrderByUpdatedAtDesc(userId, ACTIVE_STATUS);
  // 简单关键词匹配
  List<UserMemoryEntity> relevant = new ArrayList<>();
  for (UserMemoryEntity m : all) {
    if (hasKeywordOverlap(m.getMemoryValue(), userText) || hasKeywordOverlap(m.getMemoryKey(), userText)) {
      relevant.add(m);
    }
  }
  return relevant.size() > 5 ? relevant.subList(0, 5) : relevant;
}
```

**适用场景**：用户说"就像上次说的那样"时，主动查找相关历史记忆。

**成本**：增加一次 DB 查询（已有数据，无需 LLM 调用），延迟可忽略。

### 方案 C：LLM 召回（最进阶，不推荐当前阶段）

调用 LLM 提取用户消息的主题，再搜索记忆。延迟较高（+500ms），适合后续优化。

---

## 七、实施步骤

### 第一步：意图分类基础设施（1小时）

1. 新建 `ConversationIntent` 枚举（或用 String 常量）
2. 在 `XiaozhiWebSocketHandler` 中实现 `classifyIntent` 方法
3. 将 `filterMcpToolsByIntent` 的关键词逻辑迁移到 `classifyIntent`

### 第二步：上下文分流（1小时）

4. `ChatContext` 新增 `intent` 字段
5. `ChatService.recentContextMessages` 增加 `intent` 参数，控制条数和 token 预算
6. `ChatService.streamSendMessageWithTools` 和 `streamSendMessage` 中调用 `classifyIntent`，设置 `ctx.setIntent()`
7. `UserMemoryService.buildMemoryProfile` 增加重载方法

### 第三步：buildChatMessages 适配（30分钟）

8. `ZhipuLlmGateway.buildChatMessages` 根据 `intent` 调整：
   - 历史消息遍历策略（全量 vs 最后1条）
   - 摘要截断长度（400 vs 200）
   - 画像截断长度（1000 vs 800）

### 第四步：设备流串联（30分钟）

9. `XiaozhiWebSocketHandler.streamSpeakReply` 中调用 `classifyIntent`
10. `buildReplyTools` 接收 `intent` 参数
11. 将 `intent` 传递到 `chatService.streamSendMessageWithTools`

### 第五步：验证（30分钟）

12. 编译 + 测试
13. 日志验证：观察 `[LLM_DEBUG]` 中 CHAT 意图时消息条数是否增加
14. 场景测试：
    - 连续 3 轮情绪聊天后第 4 轮：模型是否能接续上下文
    - 情绪聊天中突然说"让机器人走两步"：是否立即触发工具

---

## 八、风险与应对

| 风险 | 影响 | 应对 |
|---|---|---|
| 关键词遗漏导致 CHAT 误判为 TASK | 工具加载但不需要，轻微 token 浪费 | TASK 意图仍保留后端工具，不影响聊天质量 |
| 关键词误命中导致 TASK 误判为 CHAT | 工具未加载，设备不响应 | 关键词列表保守设计，"走/跳/拍"等高频控制词覆盖面广 |
| CHAT 意图 token 预算超限 | Prompt 过长影响响应速度 | token 预算硬上限 1500，超出时从最旧消息开始截断 |
| 意图频繁切换 | 上下文忽长忽短 | 每条消息独立分类，无状态依赖，行为可预测 |

---

## 九、预期效果

| 指标 | 优化前（P0+P1后） | 本方案后 |
|---|---|---|
| TASK 意图工具调用率 | ✅ 高 | ✅ 保持高（不变） |
| CHAT 意图对话连贯性 | ❌ 差（只有1条历史） | ✅ 好（6条历史+400字摘要+20条记忆） |
| CHAT 意图 Prompt 大小 | ~1.5K tokens | ~4K tokens |
| TASK 意图 Prompt 大小 | ~2K tokens | ~2K tokens（不变） |
| 额外延迟 | 0ms | 0ms（关键词分类无延迟） |
