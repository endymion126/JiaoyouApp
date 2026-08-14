<script setup>
import { ref } from 'vue'
import { apiRequest, uploadFileRequest } from '../../common/api'

const recorder = uni.getRecorderManager()
const recording = ref(false)
const uploading = ref(false)
const asrText = ref('')
const currentSessionId = ref(uni.getStorageSync('currentSessionId') || null)
const lastAudioPath = ref('')
const recordStartedAt = ref(0)
const recordDuration = ref(0)
const recordFormat = 'wav'

recorder.onStart(() => {
  recording.value = true
  recordStartedAt.value = Date.now()
  recordDuration.value = 0
  asrText.value = ''
})

recorder.onStop(async result => {
  recording.value = false
  recordDuration.value = Date.now() - recordStartedAt.value
  lastAudioPath.value = result.tempFilePath
  if (recordDuration.value < 800) {
    uni.showToast({ title: '说话时间太短', icon: 'none' })
    return
  }
  await uploadAsr(result.tempFilePath)
})

recorder.onError(error => {
  recording.value = false
  uni.showToast({ title: error.errMsg || '录音失败', icon: 'none' })
})

function start() {
  if (uploading.value) return
  recorder.start({
    duration: 60000,
    sampleRate: 16000,
    numberOfChannels: 1,
    encodeBitRate: 48000,
    format: recordFormat
  })
}

function end() {
  if (!recording.value) return
  recorder.stop()
}

async function uploadAsr(filePath) {
  if (!filePath) return
  uploading.value = true
  uni.showLoading({ title: '转写中' })
  try {
    const result = await uploadFileRequest('/api/v1/speech/asr', filePath, {
      formData: { filename: 'voice.' + recordFormat }
    })
    asrText.value = result.text || ''
    if (!asrText.value) {
      uni.showToast({ title: result.message || '没有识别到声音', icon: 'none' })
      return
    }
    uni.showToast({ title: result.provider ? '转写完成' : '已转写', icon: 'none' })
  } catch (error) {
    uni.showToast({ title: error.message || '转写失败', icon: 'none' })
  } finally {
    uploading.value = false
    uni.hideLoading()
  }
}

async function resolveSessionId() {
  if (currentSessionId.value) return currentSessionId.value
  const session = await apiRequest('/api/v1/chat/sessions', {
    method: 'POST',
    data: { title: '语音聊天', source: 'APP' }
  })
  currentSessionId.value = session.id
  uni.setStorageSync('currentSessionId', session.id)
  return session.id
}

async function sendToChat() {
  if (!asrText.value) {
    uni.showToast({ title: '请先录音转写', icon: 'none' })
    return
  }
  uni.setStorageSync('pendingVoiceText', asrText.value)
  uni.switchTab({ url: '/pages/chat/chat' })
}
</script>
<template>
  <view class="page voice-page">
    <view class="top-title">语音模式<text class="main">我在认真听</text></view>
    <view class="wave" :class="{ active: recording }">
      <view class="mic" @touchstart="start" @touchend="end" @touchcancel="end">🎙</view>
    </view>
    <view class="hint">按住说话，松开后上传录音，由 Whisper 转文字。</view>
    <view class="status">{{ recording ? '正在录音...' : uploading ? '正在转写...' : lastAudioPath ? ('录音 ' + Math.round(recordDuration / 1000) + ' 秒，已上传') : '等待录音' }}</view>
    <view class="card asr"><text class="label">Whisper 转写预览</text><view>{{ asrText || '转写文字会显示在这里' }}</view></view>
    <view class="primary-btn" @tap="sendToChat">发送给小晴</view>
  </view>
</template>
<style scoped lang="scss">.voice-page{text-align:center}.wave{height:430rpx;display:flex;align-items:center;justify-content:center;position:relative}.wave::before,.wave::after{content:'';position:absolute;width:360rpx;height:360rpx;border-radius:50%;border:2rpx solid rgba(233,120,95,.2);animation:pulse 2.4s infinite}.wave::after{width:260rpx;height:260rpx;animation-delay:.25s}.mic{width:180rpx;height:180rpx;border-radius:64rpx;background:#e9785f;color:#fff;display:flex;align-items:center;justify-content:center;font-size:70rpx;box-shadow:0 30rpx 70rpx rgba(233,120,95,.32);z-index:2}.active .mic{transform:scale(.96);background:#2f3d4e}.hint{color:#81776c;line-height:1.7;margin-bottom:16rpx}.status{color:#e9785f;font-weight:800;margin-bottom:24rpx}.asr{text-align:left;padding:30rpx;margin-bottom:28rpx}.label{color:#81776c}.asr view{margin-top:12rpx;font-size:30rpx;line-height:1.6;min-height:90rpx}@keyframes pulse{to{transform:scale(1.18);opacity:.08}}</style>
