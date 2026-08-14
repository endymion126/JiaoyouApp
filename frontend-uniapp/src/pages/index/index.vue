<script setup>
import { ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import AvatarStage from '../../components/AvatarStage.vue'
import { voiceMessageUnreadCount } from '../../common/api'
const unreadCount = ref(0)
function go(url, tab) { tab ? uni.switchTab({ url }) : uni.navigateTo({ url }) }
onShow(async () => {
  try {
    const res = await voiceMessageUnreadCount()
    unreadCount.value = (res && res.count) || 0
  } catch (e) {
    unreadCount.value = 0
  }
})
</script>
<template><view class="page"><view class="top-title">晚上好<text class="main">今天心里天气如何？</text></view><AvatarStage state="idle" caption="小晴 · 等你开口" /><view class="card weather"><view><text class="weather-title">情绪天气</text><text class="soft-text">微阴转晴 · 适合把心里的结说出来</text></view><text class="weather-icon">🌤️</text></view><view class="grid"><view class="quick" @tap="go('/pages/chat/voice')"><text>🎙️</text><b>按住说话</b></view><view class="quick" @tap="go('/pages/chat/chat', true)"><text>✦</text><b>和小晴聊聊</b></view><view class="quick" @tap="go('/pages/emotion/checkin')"><text>🌿</text><b>记录心情</b></view><view class="quick" @tap="go('/pages/device/list')"><text>💡</text><b>连接设备</b></view><view class="quick" @tap="go('/pages/device/voice-messages')"><text>📨</text><b>语音留言</b><text v-if="unreadCount > 0" class="badge">{{ unreadCount }}</text></view></view></view></template>
<style scoped lang="scss">.weather{padding:30rpx;margin-bottom:24rpx;display:flex;align-items:center;justify-content:space-between}.weather-title{display:block;font-size:34rpx;font-weight:900;margin-bottom:8rpx}.weather-icon{font-size:72rpx}.grid{display:grid;grid-template-columns:1fr 1fr;gap:20rpx}.quick{min-height:150rpx;border-radius:40rpx;background:rgba(255,250,241,.72);border:1rpx solid rgba(54,43,35,.1);padding:28rpx;box-shadow:0 18rpx 44rpx rgba(58,44,28,.1)}.quick text{display:block;font-size:48rpx;margin-bottom:18rpx}.quick b{font-size:30rpx}.quick{position:relative}.quick .badge{position:absolute;top:14rpx;right:18rpx;min-width:34rpx;height:34rpx;line-height:34rpx;padding:0 8rpx;border-radius:999rpx;background:#e94f4f;color:#fff;font-size:22rpx;font-weight:800;text-align:center;display:block;margin-bottom:0}</style>
