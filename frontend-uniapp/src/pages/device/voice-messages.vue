<script setup>
import { ref, onUnmounted } from 'vue'
import { onLoad } from '@dcloudio/uni-app'
import { apiRequest, listVoiceMessages, uploadVoiceMessage, markVoiceMessageRead, downloadVoiceMessageAudio } from '../../common/api'

const deviceId = ref('')
const deviceName = ref('设备')
const messages = ref([])
const loading = ref(false)
const sending = ref(false)
const recording = ref(false)
const recordStartedAt = ref(0)
const playingId = ref(0)
const errorMsg = ref('')
const recordFormat = 'wav'

const recorder = uni.getRecorderManager()

recorder.onStart(() => {
  recording.value = true
  recordStartedAt.value = Date.now()
})

recorder.onStop(async result => {
  recording.value = false
  const duration = Date.now() - recordStartedAt.value
  if (duration < 800) {
    uni.showToast({ title: '说话时间太短', icon: 'none' })
    return
  }
  await sendVoice(result.tempFilePath)
})

recorder.onError(error => {
  recording.value = false
  uni.showToast({ title: (error && error.errMsg) || '录音失败', icon: 'none' })
})

async function resolveDevice() {
  const list = await apiRequest('/api/v1/devices')
  if (list && list.length) {
    deviceId.value = list[0].deviceId || ''
    deviceName.value = list[0].name || '设备'
  }
}

async function loadMessages() {
  loading.value = true
  errorMsg.value = ''
  try {
    const data = await listVoiceMessages()
    messages.value = Array.isArray(data) ? data : []
  } catch (error) {
    errorMsg.value = error.message || '加载失败'
  } finally {
    loading.value = false
  }
}

function startRecord() {
  if (sending.value || recording.value || !deviceId.value) return
  recorder.start({
    duration: 60000,
    sampleRate: 16000,
    numberOfChannels: 1,
    encodeBitRate: 48000,
    format: recordFormat
  })
}

function endRecord() {
  if (!recording.value) return
  recorder.stop()
}

async function sendVoice(filePath) {
  if (!filePath) return
  sending.value = true
  uni.showLoading({ title: '发送中' })
  try {
    await uploadVoiceMessage(filePath, deviceId.value)
    uni.showToast({ title: '留言已发送', icon: 'success' })
    await loadMessages()
  } catch (error) {
    uni.showToast({ title: error.message || '发送失败', icon: 'none' })
  } finally {
    sending.value = false
    uni.hideLoading()
  }
}

let currentAudio = null

function stopAudio() {
  if (currentAudio) {
    try { currentAudio.stop() } catch (e) {}
    currentAudio = null
  }
  playingId.value = 0
}

async function play(vm) {
  stopAudio()
  playingId.value = vm.id
  uni.showLoading({ title: '加载语音' })
  try {
    const tempFilePath = await downloadVoiceMessageAudio(vm.id)
    const ctx = uni.createInnerAudioContext()
    currentAudio = ctx
    ctx.src = tempFilePath
    ctx.onEnded(() => { stopAudio() })
    ctx.onError(() => { stopAudio(); uni.showToast({ title: '播放失败', icon: 'none' }) })
    ctx.play()
    if (vm.direction === 'DEVICE_TO_APP' && vm.status === 'UNREAD') {
      markVoiceMessageRead(vm.id).then(() => loadMessages()).catch(() => {})
    }
  } catch (error) {
    uni.showToast({ title: error.message || '加载失败', icon: 'none' })
    stopAudio()
  } finally {
    uni.hideLoading()
  }
}

function directionLabel(vm) {
  return vm.direction === 'DEVICE_TO_APP' ? '设备留言' : '我发出的'
}

function formatTime(vm) {
  const t = vm.createdAt
  if (!t) return ''
  const d = new Date(t)
  const pad = n => (n < 10 ? '0' + n : '' + n)
  return d.getMonth() + 1 + '-' + pad(d.getDate()) + ' ' + pad(d.getHours()) + ':' + pad(d.getMinutes())
}

onLoad(async (options) => {
  const id = decodeURIComponent(options.deviceId || '')
  if (id) {
    deviceId.value = id
    deviceName.value = options.name ? decodeURIComponent(options.name) : '设备'
  } else {
    await resolveDevice()
  }
  await loadMessages()
})

onUnmounted(stopAudio)
</script>

<template>
  <view class="page">
    <view class="hero">
      <text class="hero-title">{{ deviceName }} · 语音留言</text>
      <text class="hero-sub">按住下方按钮录音，松开后自动转写并发送给设备</text>
    </view>

    <view class="record-bar" :class="{ active: recording }">
      <view class="mic-btn" @touchstart="startRecord" @touchend="endRecord" @touchcancel="endRecord">
        <text class="mic-icon">{{ recording ? '松开' : '按住' }}</text>
      </view>
      <text class="record-status">{{ recording ? '正在录音...' : sending ? '发送中...' : '按住说话，松开发送' }}</text>
    </view>

    <view class="section-title">留言记录</view>
    <view v-if="loading" class="empty">加载中...</view>
    <view v-else-if="errorMsg" class="empty">{{ errorMsg }}</view>
    <view v-else-if="!messages.length" class="empty">还没有留言，按住上方按钮发一条吧。</view>
    <view v-for="vm in messages" :key="vm.id" class="card msg" :class="{ mine: vm.direction === 'APP_TO_DEVICE' }">
      <view class="msg-head">
        <text class="dir-tag">{{ directionLabel(vm) }}</text>
        <text class="msg-time">{{ formatTime(vm) }}</text>
        <text v-if="vm.direction === 'DEVICE_TO_APP' && vm.status === 'UNREAD'" class="unread-dot">未读</text>
      </view>
      <view class="msg-text">{{ vm.asrText || '（无文字内容）' }}</view>
      <view class="play-btn" @tap="play(vm)">
        <text>{{ playingId === vm.id ? '播放中...' : '播放语音' }}</text>
      </view>
    </view>
  </view>
</template>

<style scoped lang="scss">
.page{padding:24rpx}
.hero{border-radius:40rpx;background:linear-gradient(145deg,#2f3d4e,#617084);color:#fff7e8;padding:36rpx;margin-bottom:24rpx;box-shadow:0 24rpx 60rpx rgba(47,61,78,.22)}
.hero-title{display:block;font-size:38rpx;font-weight:900;margin-bottom:14rpx}
.hero-sub{display:block;color:rgba(255,247,232,.78);line-height:1.6;font-size:25rpx}
.record-bar{display:flex;flex-direction:column;align-items:center;padding:36rpx 0 30rpx;background:rgba(255,250,241,.72);border:1rpx solid rgba(54,43,35,.1);border-radius:40rpx;margin-bottom:28rpx}
.record-bar.active{background:rgba(233,120,95,.1)}
.mic-btn{width:180rpx;height:180rpx;border-radius:50%;background:#e9785f;color:#fff;display:flex;align-items:center;justify-content:center;font-size:32rpx;font-weight:900;box-shadow:0 24rpx 56rpx rgba(233,120,95,.3)}
.record-bar.active .mic-btn{transform:scale(.94);background:#2f3d4e}
.record-status{margin-top:22rpx;color:#81776c;font-size:26rpx}
.section-title{font-size:30rpx;font-weight:900;color:#3f352c;margin:8rpx 0 18rpx}
.empty{padding:40rpx 24rpx;color:#81776c;line-height:1.6;text-align:center;background:rgba(255,250,241,.72);border-radius:32rpx}
.msg{padding:26rpx;margin-bottom:18rpx}
.msg.mine{background:rgba(233,120,95,.08)}
.msg-head{display:flex;align-items:center;gap:14rpx;margin-bottom:14rpx}
.dir-tag{font-size:23rpx;font-weight:800;color:#fff;background:#617084;padding:4rpx 16rpx;border-radius:999rpx}
.msg.mine .dir-tag{background:#e9785f}
.msg-time{font-size:23rpx;color:#aaa}
.unread-dot{font-size:21rpx;color:#fff;background:#e94f4f;padding:2rpx 14rpx;border-radius:999rpx}
.msg-text{font-size:29rpx;line-height:1.6;color:#3f352c;min-height:40rpx}
.play-btn{margin-top:18rpx;align-self:flex-start;padding:12rpx 28rpx;border-radius:999rpx;background:rgba(47,61,78,.1);color:#2f3d4e;font-size:25rpx;font-weight:800}
</style>
