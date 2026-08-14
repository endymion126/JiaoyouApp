# 情绪陪伴项目前端 UI 设计说明

> 设计对象：微信小程序 + Android App，UniApp 跨端实现。  
> 设计稿：`ui-design/index.html`  
> 视觉方向：温暖纸感、柔和生命体、睡前暖光、情绪翻译官。

---

## 1. 设计定位

本项目不做医疗化、冷冰冰的工具界面，而是做“一个愿意被打开的情绪陪伴空间”。核心感受是：温暖、可信、轻盈、有边界。

**关键词：**

- 情绪翻译官；
- AI 小伙伴；
- 睡前暖光；
- 纸感日记；
- 语音陪伴；
- 适老友好；
- 非强干预、非评判。

---

## 2. 设计稿页面清单

| 编号 | 页面 | 用途 | 第一期开发表优先级 |
|---|---|---|---|
| 01 | 首页 | 情绪天气、虚拟形象、快捷入口 | P0 |
| 02 | AI 聊天 | 文本聊天、虚拟形象状态 | P0 |
| 03 | 语音聊天 | 按住说话、Whisper ASR、edge-tts 播放 | P0 |
| 04 | 情绪签到 | 30 秒情绪记录 | P0 |
| 05 | 情绪趋势 | 7 天趋势、使用摘要、小晴观察 | P1 |
| 06 | 设备绑定 | 小智 ESP32 / 小暖灯绑定和状态 | P0 |
| 07 | 老人端陪伴 | 大字、语音优先、低操作 | P1 |
| 08 | 家属端概览 | 摘要、设备状态、行动建议 | P2 |

---

## 3. 视觉系统

### 3.1 色彩

| 名称 | 色值 | 用途 |
|---|---|---|
| Warm Paper | `#fbf4e8` | 页面主背景 |
| Paper Light | `#fffaf1` | 卡片背景 |
| Sunset Gold | `#f6b85a` | 温暖情绪、主视觉光源 |
| Coral | `#e9785f` | 语音按钮、强调操作 |
| Moss | `#7c9b79` | 平静、自然、完成状态 |
| Aqua | `#83b8b5` | 呼吸、舒缓、趋势图 |
| Night Blue | `#263548` | 聊天气泡、夜间模式、安全提醒 |
| Lilac | `#b9aacd` | 柔和装饰、梦境感 |
| Ink | `#25211d` | 主文字 |
| Muted | `#81776c` | 次级文字 |

### 3.2 字体

设计稿使用系统可用字体：

- 中文：`PingFang SC`、`Hiragino Sans GB`、`Microsoft YaHei`；
- 标题氛围：`Georgia` + 中文宋体回退；
- UniApp 落地建议：小程序端使用系统字体即可，重点通过字号、字重、间距实现质感。

### 3.3 卡片规范

| 类型 | 圆角 | 背景 | 阴影 |
|---|---|---|---|
| 主卡片 | 28–38px | 半透明暖白 | 柔和投影 |
| 快捷入口 | 22px | 白色 55–65% 透明 | 轻投影 |
| 底部 Tab | 28px | 深色半透明 | 强投影 |
| 设备卡片 | 28px | 深蓝渐变 | 中投影 |

UniApp 中建议转为：

- 主卡片圆角：`32rpx`–`48rpx`；
- 页面左右边距：`32rpx`–`40rpx`；
- 大按钮高度：`96rpx`–`112rpx`。

---

## 4. 虚拟形象设计

第一期不做复杂 3D，使用多张 GIF 表情动图即可。

### 4.1 状态枚举

| 状态 | 文件建议 | 触发场景 |
|---|---|---|
| idle | `idle.gif` | 首页待机、无输入 |
| listening | `listening.gif` | 用户输入、录音中、设备聆听中 |
| thinking | `thinking.gif` | 等待 LLM / ASR / TTS |
| comforting | `comforting.gif` | 用户表达低落、委屈、孤独 |
| happy | `happy.gif` | 用户完成记录、正向反馈 |
| guiding | `guiding.gif` | 引导练习、复盘、睡前清空 |
| alert | `alert.gif` | 高风险边界提醒 |
| sleep | `sleep.gif` | 睡前模式 |

### 4.2 前后端字段

后端聊天接口建议返回：

```json
{
  "content": "我在听，你可以慢慢说。",
  "avatarState": "comforting",
  "emotionTags": ["委屈", "疲惫"]
}
```

前端统一映射：

```ts
const avatarMap = {
  idle: '/static/avatar/xiaoqing/idle.gif',
  listening: '/static/avatar/xiaoqing/listening.gif',
  thinking: '/static/avatar/xiaoqing/thinking.gif',
  comforting: '/static/avatar/xiaoqing/comforting.gif',
  happy: '/static/avatar/xiaoqing/happy.gif',
  guiding: '/static/avatar/xiaoqing/guiding.gif',
  alert: '/static/avatar/xiaoqing/alert.gif',
  sleep: '/static/avatar/xiaoqing/sleep.gif'
}
```

---

## 5. UniApp 页面映射

```text
pages/
  ├── index/index                 首页
  ├── chat/chat                   AI 聊天页
  ├── chat/voice                  语音聊天页
  ├── emotion/checkin             情绪签到
  ├── emotion/history             情绪趋势
  ├── device/list                 设备管理
  ├── device/bind                 设备绑定
  ├── elder/home                  老人端陪伴，可后置
  ├── family/overview             家属端概览，可后置
  └── profile/index               我的
```

### 5.1 组件拆分

| 组件 | 说明 |
|---|---|
| `AvatarStage` | 虚拟形象区域，接收 `avatarState` |
| `EmotionWeatherCard` | 首页情绪天气卡片 |
| `QuickActionGrid` | 快捷入口网格 |
| `ChatBubble` | AI/用户气泡 |
| `VoiceRecorder` | 按住说话、ASR 状态、波纹动画 |
| `EmotionPicker` | 情绪选择 |
| `IntensitySlider` | 情绪强度选择 |
| `DeviceStatusCard` | 设备在线、电量、固件 |
| `WarmTabBar` | 自定义底部导航 |
| `UsageSummaryCard` | 用量与趋势摘要 |

---

## 6. 交互说明

### 6.1 首页

- 打开后显示虚拟形象待机状态；
- 根据最近一次情绪记录显示“情绪天气”；
- 快捷入口：睡前清空、按住说话、3 分钟呼吸、记录心情；
- 点击虚拟形象进入聊天页。

### 6.2 聊天页

- 用户输入时本地切换 `listening`；
- 请求发送后切换 `thinking`；
- 后端返回 `avatarState` 后切换对应 GIF；
- 高风险边界提醒使用 `alert`，颜色以深蓝为主，不使用过度刺激的大红色。

### 6.3 语音页

- 按住说话显示波纹；
- 松开后上传音频到后端；
- Whisper 返回转写文本；
- 用户可确认或直接发送；
- AI 回复后 edge-tts 自动播放，可关闭自动播放。

### 6.4 设备绑定

- 支持扫码绑定和输入绑定码；
- 展示设备在线、电量、固件、最近心跳；
- 设备语音聊天状态可同步到 App 页面。

---

## 7. 跨端注意事项

### 7.1 微信小程序

- GIF 资源体积要控制，建议单张 < 500KB，必要时 WebP/序列帧降级；
- 录音需要用户授权；
- WebSocket、上传音频、下载 TTS 音频都需要配置合法域名；
- 背景模糊和复杂 CSS 可降级，避免真机卡顿；
- 推荐使用 `rpx`，核心视觉按 390px 宽度换算。

### 7.2 Android App

- 录音权限更灵活，可优化成更自然的语音体验；
- TTS 音频可本地缓存；
- 可以比小程序使用更多动画；
- 后续可加入系统通知、桌面小组件、蓝牙配网。

---

## 8. 设计落地优先级

### P0

- 首页；
- AI 聊天；
- 语音聊天；
- 情绪签到；
- 设备绑定；
- 虚拟形象 GIF 状态机。

### P1

- 情绪趋势；
- 练习工具；
- 用量统计；
- 老人端大字模式。

### P2

- 家属端概览；
- 多虚拟形象；
- 主题皮肤；
- 更完整的动效系统。

---

## 9. 资源建议

```text
static/
  ├── avatar/
  │   ├── xiaoqing/
  │   │   ├── idle.gif
  │   │   ├── listening.gif
  │   │   ├── thinking.gif
  │   │   ├── comforting.gif
  │   │   ├── happy.gif
  │   │   ├── guiding.gif
  │   │   ├── alert.gif
  │   │   └── sleep.gif
  │   └── xiaonuan/
  │       └── ...
  ├── icons/
  └── textures/
```

第一期可以先用占位 GIF，后续再交给设计师/动效师统一绘制。

