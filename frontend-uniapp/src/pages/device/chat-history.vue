<script setup>
import { ref, computed } from 'vue'
import { onLoad } from '@dcloudio/uni-app'
import { apiRequest } from '../../common/api'

const deviceId = ref('')
const deviceName = ref('设备聊天记录')
const messages = ref([])
const loading = ref(false)
const loaded = ref(false)
const selectedDate = ref('')
const today = (() => {
  const d = new Date()
  const p = (n) => (n < 10 ? "0" + n : "" + n)
  return d.getFullYear() + "-" + p(d.getMonth() + 1) + "-" + p(d.getDate())
})()

onLoad((options) => {
  deviceId.value = decodeURIComponent(options.deviceId || '')
  deviceName.value = decodeURIComponent(options.name || '设备聊天记录')
  if (deviceId.value) {
    uni.setNavigationBarTitle({ title: deviceName.value + ' · 聊天记录' })
    loadHistory()
  }
})

async function loadHistory() {
  if (!deviceId.value) return
  loading.value = true
  try {
    const options = selectedDate.value ? { data: { date: selectedDate.value } } : {}
    const data = await apiRequest('/api/v1/chat/devices/' + encodeURIComponent(deviceId.value) + '/messages', options)
    messages.value = Array.isArray(data) ? data : []
  } catch (error) {
    uni.showToast({ title: error.message || '加载失败', icon: 'none' })
  } finally {
    loading.value = false
    loaded.value = true
  }
}

function onDateChange(e) {
  selectedDate.value = (e && e.detail && e.detail.value) || ''
  loadHistory()
}

function clearDate() {
  selectedDate.value = ''
  loadHistory()
}

function pad(n) {
  return n < 10 ? '0' + n : '' + n
}

function dayLabel(iso) {
  const d = new Date(iso)
  if (isNaN(d.getTime())) return ''
  return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate())
}

function timeLabel(iso) {
  const d = new Date(iso)
  if (isNaN(d.getTime())) return ''
  return pad(d.getHours()) + ':' + pad(d.getMinutes())
}

const timeline = computed(() => {
  let lastDay = ''
  return messages.value.map((message) => {
    const day = dayLabel(message.createdAt)
    const showDay = day !== lastDay
    lastDay = day
    return {
      id: message.id,
      role: message.role,
      content: message.content,
      emotionTags: message.emotionTags,
      day: day,
      showDay: showDay,
      time: timeLabel(message.createdAt)
    }
  })
})
</script>

<template>
  <view class="page">
    <view class="top-title">{{ deviceName }}<text class="main">设备聊天记录</text></view>

    <view class="filter-bar">
      <picker mode="date" :value="selectedDate" :end="today" @change="onDateChange">
        <view class="date-pill" :class="{ active: selectedDate }">
          <text class="date-icon">📅</text>
          <text>{{ selectedDate || '按日期查询' }}</text>
        </view>
      </picker>
      <view v-if="selectedDate" class="clear-pill" @tap="clearDate">全部记录</view>
    </view>

    <view v-if="loading && !timeline.length" class="empty card">正在加载聊天记录…</view>

    <view v-else-if="!timeline.length && loaded" class="empty card">
      {{ selectedDate ? '该日期暂无聊天记录' : '暂无聊天记录。设备语音对话后，记录会显示在这里。' }}
      <view class="primary-btn refresh-btn" @tap="loadHistory">刷新</view>
    </view>

    <view v-else class="messages">
      <view v-for="item in timeline" :key="item.id">
        <view v-if="item.showDay" class="day-sep">{{ item.day }}</view>
        <view class="bubble" :class="item.role === 'USER' ? 'me' : 'ai'">
          <view class="bubble-text">{{ item.content }}</view>
          <view class="bubble-meta">
            <text v-if="item.emotionTags" class="tag">{{ item.emotionTags }}</text>
            <text class="time">{{ item.time }}</text>
          </view>
        </view>
      </view>
      <view v-if="timeline.length" class="primary-btn refresh-btn" @tap="loadHistory">刷新记录</view>
    </view>
  </view>
</template>

<style scoped lang="scss">
.filter-bar{display:flex;align-items:center;gap:18rpx;margin:6rpx 0 26rpx}
.date-pill{display:flex;align-items:center;gap:12rpx;height:76rpx;padding:0 28rpx;border-radius:999rpx;background:rgba(255,250,241,.78);border:1rpx solid rgba(54,43,35,.1);color:#3f352c;font-size:27rpx;font-weight:700;box-shadow:0 12rpx 30rpx rgba(58,44,28,.08)}
.date-pill.active{background:#e9785f;color:#fffaf1;border-color:transparent}
.date-icon{font-size:30rpx}
.clear-pill{height:76rpx;padding:0 28rpx;border-radius:999rpx;background:rgba(47,61,78,.08);color:#2f3d4e;font-size:25rpx;font-weight:700;display:flex;align-items:center}
.messages{padding-bottom:60rpx}
.empty{padding:40rpx;line-height:1.7;color:#81776c;text-align:center}
.day-sep{text-align:center;color:#a99c8d;font-size:23rpx;margin:30rpx 0 18rpx}
.bubble{max-width:82%;padding:22rpx 28rpx;margin:18rpx 0;border-radius:34rpx;line-height:1.6;font-size:28rpx;box-shadow:0 16rpx 40rpx rgba(58,44,28,.1)}
.bubble-text{white-space:pre-wrap;word-break:break-word}
.ai{background:rgba(255,250,241,.9);border-top-left-radius:10rpx}
.me{margin-left:auto;background:#2f3d4e;color:#fff7e8;border-top-right-radius:10rpx}
.bubble-meta{margin-top:14rpx;display:flex;align-items:center;gap:14rpx}
.ai .bubble-meta{justify-content:flex-start}
.me .bubble-meta{justify-content:flex-end}
.tag{font-size:20rpx;padding:2rpx 14rpx;border-radius:999rpx;background:rgba(111,90,72,.12);color:#8b745f}
.me .tag{background:rgba(255,255,255,.16);color:#fff7e8}
.time{font-size:20rpx;opacity:.7}
.refresh-btn{margin:40rpx 0 10rpx;height:84rpx}
</style>