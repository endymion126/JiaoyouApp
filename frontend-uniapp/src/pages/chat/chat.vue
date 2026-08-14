<script setup>
import { nextTick, onBeforeUnmount, ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import AvatarStage from '../../components/AvatarStage.vue'
import { apiRequest, downloadFileRequest, uploadFileRequest } from '../../common/api'

const inputText = ref('')
const avatarState = ref('comforting')
const scrollIntoView = ref('msg-0')
const currentSessionId = ref(null)
const currentAudioMessageIndex = ref(null)
const recorder = uni.getRecorderManager()
const recording = ref(false)
const voiceUploading = ref(false)
const voiceHint = ref('按住说话')
const inputMode = ref('text')
const recordStartedAt = ref(0)
const recordFormat = 'wav'
let audioContext = null
let ttsTaskId = 0
let messageSeed = 0
let cancelNextRecordStop = false
const messages = ref([
  createMessage('ai', '我在。你可以不用组织得很清楚，先把最难受的那一句说出来就好。')
])

recorder.onStart(() => {
  recording.value = true
  recordStartedAt.value = Date.now()
  voiceHint.value = '正在听你说…松开发送'
})

recorder.onStop(async result => {
  recording.value = false
  if (cancelNextRecordStop) {
    cancelNextRecordStop = false
    voiceHint.value = '按住说话'
    return
  }
  const duration = Date.now() - recordStartedAt.value
  if (duration < 800) {
    voiceHint.value = '按住说话'
    uni.showToast({ title: '说话时间太短', icon: 'none' })
    return
  }
  await uploadVoiceAndSend(result.tempFilePath)
})

recorder.onError(error => {
  recording.value = false
  voiceUploading.value = false
  voiceHint.value = '按住说话'
  uni.showToast({ title: error.errMsg || '录音失败', icon: 'none' })
})

function createTtsState() {
  return { status: 'idle', playing: false, tempFilePath: '', error: '' }
}

function createMessage(role, content) {
  return {
    id: 'msg-' + Date.now() + '-' + (++messageSeed),
    role,
    content,
    tts: role === 'ai' ? createTtsState() : null
  }
}

function scrollToLatest() {
  nextTick(() => {
    scrollIntoView.value = 'msg-' + (messages.value.length - 1)
  })
}

function pushMessage(message) {
  messages.value.push(message)
  scrollToLatest()
  return messages.value.length - 1
}

function updateMessageTts(index, patch) {
  const message = messages.value[index]
  if (!message || message.role !== 'ai') return
  messages.value[index] = Object.assign({}, message, {
    tts: Object.assign({}, message.tts || createTtsState(), patch)
  })
}

function stopCurrentAudio() {
  if (currentAudioMessageIndex.value !== null) {
    updateMessageTts(currentAudioMessageIndex.value, { playing: false })
  }
  if (!audioContext) return
  try {
    audioContext.stop()
    audioContext.destroy()
  } catch (error) {}
  audioContext = null
  currentAudioMessageIndex.value = null
}

function resetAllPlayingState() {
  messages.value.forEach((message, index) => {
    if (message.role === 'ai' && message.tts && message.tts.playing) {
      updateMessageTts(index, { playing: false })
    }
  })
}

function cancelPendingTtsWork() {
  ++ttsTaskId
  messages.value.forEach((message, index) => {
    if (message.role !== 'ai' || !message.tts || message.tts.status !== 'loading') return
    updateMessageTts(index, {
      status: message.tts.tempFilePath ? 'ready' : 'idle',
      playing: false
    })
  })
}

function getTtsButtonText(item) {
  if (!item.tts) return ''
  if (item.tts.status === 'loading') return '生成中…'
  if (item.tts.status === 'error') return '重试播放'
  if (item.tts.playing) return '暂停'
  if (item.tts.tempFilePath) return '继续播放'
  return '播放'
}

function getTtsStatusText(item) {
  if (!item.tts) return ''
  if (item.tts.status === 'loading') return '小晴正在生成语音'
  if (item.tts.status === 'error') return item.tts.error || '语音生成失败'
  if (item.tts.playing) return '正在朗读'
  if (item.tts.tempFilePath) return '语音已就绪'
  return '点击播放这段回复'
}

async function prepareAndPlayAssistantTts(index) {
  const message = messages.value[index]
  if (!message || message.role !== 'ai') return

  const text = String(message.content || '').trim()
  if (!text) return

  const taskId = ++ttsTaskId
  stopCurrentAudio()
  updateMessageTts(index, { status: 'loading', playing: false, error: '' })

  try {
    const tts = await apiRequest('/api/v1/speech/tts', {
      method: 'POST',
      data: { text },
      timeout: 60000
    })
    if (taskId !== ttsTaskId) return
    if (!tts || !tts.audioUrl) throw new Error('TTS 没有返回音频地址')

    const audioFile = await downloadFileRequest(tts.audioUrl, { timeout: 60000 })
    if (taskId !== ttsTaskId) return

    updateMessageTts(index, { status: 'ready', tempFilePath: audioFile.tempFilePath, error: '' })
    playPreparedAudio(index, audioFile.tempFilePath, taskId)
  } catch (error) {
    if (taskId !== ttsTaskId) return
    updateMessageTts(index, {
      status: 'error',
      playing: false,
      tempFilePath: '',
      error: error.message || '语音生成失败'
    })
  }
}

function playPreparedAudio(index, tempFilePath, taskId) {
  if (!tempFilePath) return
  stopCurrentAudio()
  resetAllPlayingState()

  const context = uni.createInnerAudioContext()
  audioContext = context
  currentAudioMessageIndex.value = index
  context.autoplay = false
  context.src = tempFilePath
  context.onPlay(() => {
    if (taskId !== ttsTaskId) return
    updateMessageTts(index, { status: 'ready', playing: true, error: '' })
  })
  context.onPause(() => {
    if (taskId !== ttsTaskId) return
    updateMessageTts(index, { playing: false })
  })
  context.onStop(() => {
    if (taskId !== ttsTaskId) return
    updateMessageTts(index, { playing: false })
  })
  context.onEnded(() => {
    if (taskId !== ttsTaskId) return
    updateMessageTts(index, { playing: false })
  })
  context.onError((error) => {
    if (taskId !== ttsTaskId) return
    updateMessageTts(index, {
      status: 'error',
      playing: false,
      error: error && error.errMsg ? error.errMsg : '音频播放失败'
    })
  })
  context.play()
}

function toggleMessageTts(index) {
  const message = messages.value[index]
  if (!message || message.role !== 'ai' || !message.tts || message.tts.status === 'loading') return

  if (currentAudioMessageIndex.value === index && audioContext) {
    if (message.tts.playing) {
      audioContext.pause()
      return
    }
    audioContext.play()
    return
  }

  if (message.tts.tempFilePath) {
    const taskId = ++ttsTaskId
    playPreparedAudio(index, message.tts.tempFilePath, taskId)
    return
  }

  prepareAndPlayAssistantTts(index)
}


function startVoiceRecord() {
  if (voiceUploading.value || recording.value) return
  cancelPendingTtsWork()
  stopCurrentAudio()
  try {
    recorder.start({
      duration: 60000,
      sampleRate: 16000,
      numberOfChannels: 1,
      encodeBitRate: 48000,
      format: recordFormat
    })
  } catch (error) {
    recording.value = false
    voiceHint.value = '按住说话'
    uni.showToast({ title: error.message || '录音启动失败', icon: 'none' })
  }
}

function cancelVoiceRecord() {
  if (!recording.value) return
  cancelNextRecordStop = true
  recorder.stop()
}

function switchInputMode(mode) {
  if (mode !== 'text' && mode !== 'voice') return
  if (mode === inputMode.value) return
  if (mode === 'text') {
    cancelVoiceRecord()
    if (!voiceUploading.value) voiceHint.value = '按住说话'
  }
  inputMode.value = mode
}

function toggleInputMode() {
  switchInputMode(inputMode.value === 'text' ? 'voice' : 'text')
}

function stopVoiceRecord() {
  if (!recording.value) return
  voiceHint.value = '正在识别…'
  recorder.stop()
}

async function uploadVoiceAndSend(filePath) {
  if (!filePath) return
  voiceUploading.value = true
  voiceHint.value = '正在识别…'
  uni.showLoading({ title: '识别中' })
  try {
    const result = await uploadFileRequest('/api/v1/speech/asr', filePath, {
      formData: { filename: 'voice.' + recordFormat },
      timeout: 60000
    })
    const text = (result.text || '').trim()
    if (!text) {
      voiceHint.value = '按住说话'
      uni.showToast({ title: result.message || '没有识别到声音', icon: 'none' })
      return
    }
    voiceHint.value = '已识别，发送中…'
    await sendMessage(text)
  } catch (error) {
    uni.showToast({ title: error.message || '语音发送失败', icon: 'none' })
  } finally {
    voiceUploading.value = false
    if (!recording.value) voiceHint.value = '按住说话'
    uni.hideLoading()
  }
}

async function sendMessage(textFromVoice) {
  const text = (typeof textFromVoice === 'string' ? textFromVoice : inputText.value).trim()
  if (!text) {
    uni.showToast({ title: '先输入一句话', icon: 'none' })
    return
  }
  cancelPendingTtsWork()
  stopCurrentAudio()
  pushMessage(createMessage('me', text))
  inputText.value = ''
  avatarState.value = 'thinking'
  try {
    if (!currentSessionId.value) {
      const session = await apiRequest('/api/v1/chat/sessions', {
        method: 'POST',
        data: { title: '小晴陪伴', source: 'APP' }
      })
      currentSessionId.value = session.id
      uni.setStorageSync('currentSessionId', session.id)
    }
    const reply = await apiRequest('/api/v1/chat/sessions/' + currentSessionId.value + '/messages', {
      method: 'POST',
      data: { content: text, source: 'APP' }
    })
    avatarState.value = 'comforting'
    const replyIndex = pushMessage(createMessage('ai', reply.content))
    prepareAndPlayAssistantTts(replyIndex)
  } catch (error) {
    avatarState.value = 'comforting'
    pushMessage(createMessage('ai', '我这边暂时没连上服务，但我还在。你可以继续说。'))
    uni.showToast({ title: error.message || '发送失败', icon: 'none' })
  }
}

onShow(() => {
  const cachedSessionId = uni.getStorageSync('currentSessionId')
  if (cachedSessionId && !currentSessionId.value) currentSessionId.value = cachedSessionId

  const voiceText = uni.getStorageSync('pendingVoiceText')
  if (!voiceText) return
  uni.removeStorageSync('pendingVoiceText')
  inputText.value = voiceText
  nextTick(() => sendMessage(voiceText))
})

onBeforeUnmount(() => {
  cancelPendingTtsWork()
  stopCurrentAudio()
  cancelVoiceRecord()
})
</script>
<template>
  <view class="page chat-page">
    <AvatarStage :state="avatarState" caption="小晴 · 正在陪你" compact />
    <scroll-view class="messages" scroll-y scroll-with-animation :scroll-into-view="scrollIntoView">
      <view
        v-for="(item, index) in messages"
        :id="'msg-' + index"
        :key="item.id"
        class="bubble"
        :class="item.role"
      >
        <view class="bubble-text">{{ item.content }}</view>
        <view v-if="item.role === 'ai'" class="message-voice">
          <view class="voice-meta">{{ getTtsStatusText(item) }}</view>
          <view class="voice-action" :class="{ disabled: item.tts && item.tts.status === 'loading', playing: item.tts && item.tts.playing }" @tap.stop="toggleMessageTts(index)">
            <view class="voice-dot"></view>
            <view>{{ getTtsButtonText(item) }}</view>
          </view>
        </view>
      </view>
    </scroll-view>
    <view class="composer-shell">
      <view class="mode-switch" @tap.stop="toggleInputMode">{{ inputMode === 'text' ? '🎙' : '⌨️' }}</view>
      <view v-if="inputMode === 'voice'" class="voice-composer" :class="{ active: recording, loading: voiceUploading }">
        <view class="voice-hold" @touchstart.stop.prevent="startVoiceRecord" @touchend.stop.prevent="stopVoiceRecord" @touchcancel.stop.prevent="stopVoiceRecord">
          <view class="voice-orb">🎙</view>
          <view class="voice-copy">{{ voiceUploading ? '识别中…' : voiceHint }}</view>
        </view>
      </view>
      <view v-else class="composer">
        <input class="message-input" v-model="inputText" confirm-type="send" placeholder="输入一句话" @confirm="sendMessage()" />
        <view class="send" @tap="sendMessage()">发送</view>
      </view>
    </view>
  </view>
</template>
<style scoped lang="scss">
.chat-page{padding-bottom:220rpx}.messages{height:calc(100vh - 520rpx);padding-bottom:180rpx;box-sizing:border-box}.bubble{max-width:82%;padding:24rpx 28rpx;margin:18rpx 0;border-radius:34rpx;line-height:1.6;font-size:28rpx;box-shadow:0 16rpx 40rpx rgba(58,44,28,.1)}.bubble-text{white-space:pre-wrap}.ai{background:rgba(255,250,241,.9);border-top-left-radius:10rpx}.me{margin-left:auto;background:#2f3d4e;color:#fff7e8;border-top-right-radius:10rpx}.message-voice{margin-top:18rpx;padding-top:16rpx;border-top:1rpx solid rgba(111,90,72,.12);display:flex;align-items:center;justify-content:space-between;gap:16rpx}.voice-meta{flex:1;color:#8b745f;font-size:22rpx;line-height:1.4}.voice-action{min-width:148rpx;height:58rpx;padding:0 18rpx;border-radius:999rpx;background:#e9785f;color:#fff;display:flex;align-items:center;justify-content:center;gap:10rpx;font-size:23rpx;font-weight:800}.voice-action.playing{background:#2f3d4e}.voice-action.disabled{opacity:.58}.voice-dot{width:12rpx;height:12rpx;border-radius:999rpx;background:rgba(255,255,255,.9);box-shadow:0 0 0 8rpx rgba(255,255,255,.16)}.composer-shell{position:fixed;left:24rpx;right:24rpx;bottom:calc(18rpx + env(safe-area-inset-bottom));z-index:99;display:flex;align-items:center;gap:14rpx;padding:18rpx;border-radius:40rpx;background:rgba(251,244,232,.94);box-shadow:0 -8rpx 38rpx rgba(58,44,28,.14);backdrop-filter:blur(18rpx);box-sizing:border-box}.mode-switch{width:86rpx;height:86rpx;border-radius:30rpx;background:rgba(255,250,241,.95);display:flex;align-items:center;justify-content:center;font-size:38rpx;box-shadow:0 14rpx 34rpx rgba(58,44,28,.08);flex-shrink:0}.voice-composer{flex:1;padding:0;border-radius:34rpx;background:rgba(255,250,241,.72)}.voice-hold{height:86rpx;border-radius:28rpx;background:linear-gradient(135deg,#e9785f,#f0a36f);color:#fff;display:flex;align-items:center;justify-content:center;gap:16rpx;font-weight:900;box-shadow:0 18rpx 42rpx rgba(233,120,95,.24)}.voice-composer.active .voice-hold{background:#2f3d4e;transform:scale(.985)}.voice-composer.loading .voice-hold{opacity:.78}.voice-orb{width:46rpx;height:46rpx;border-radius:999rpx;background:rgba(255,255,255,.18);display:flex;align-items:center;justify-content:center}.voice-copy{font-size:27rpx}.composer{flex:1;display:flex;gap:16rpx}.message-input{flex:1;height:92rpx;padding:0 28rpx;border-radius:34rpx;background:rgba(255,250,241,.96)}.send{width:140rpx;height:92rpx;border-radius:34rpx;background:#e9785f;color:#fff;display:flex;align-items:center;justify-content:center;font-weight:800;flex-shrink:0}
</style>
