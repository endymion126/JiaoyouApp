<script setup>
import { ref } from 'vue'
import { apiRequest } from '../../common/api'

const selected = ref('委屈')
const intensity = ref(7)
const note = ref('给今天一个名字')
const moods = ['平静','委屈','焦虑','疲惫']

async function resolveSessionId() {
  const cachedSessionId = uni.getStorageSync('currentSessionId')
  if (cachedSessionId) return cachedSessionId
  const session = await apiRequest('/api/v1/chat/sessions', {
    method: 'POST',
    data: { title: '今日情绪记录', source: 'APP' }
  })
  uni.setStorageSync('currentSessionId', session.id)
  return session.id
}

async function submit() {
  try {
    const sessionId = await resolveSessionId()
    await apiRequest('/api/v1/emotions/checkins', {
      method: 'POST',
      data: {
        sessionId,
        emotion: selected.value,
        intensity: intensity.value,
        scene: '今日记录',
        note: note.value,
        source: 'MANUAL'
      }
    })
    uni.showToast({ title: '已记录', icon: 'success' })
  } catch (error) {
    uni.showToast({ title: error.message || '保存失败', icon: 'none' })
  }
}
</script>
<template>
  <view class="page">
    <view class="top-title">情绪记录<text class="main">记录今天</text></view>
    <view class="card note-card">
      <text class="label">给今天一个名字</text>
      <input v-model="note" maxlength="80" placeholder="例如：雨后有一点点光" />
    </view>
    <view class="moods">
      <view v-for="m in moods" :key="m" class="mood" :class="{active:selected===m}" @tap="selected=m">
        <text>{{ m==='平静'?'🌤️':m==='委屈'?'🌧️':m==='焦虑'?'🌪️':'🌙' }}</text><b>{{m}}</b>
      </view>
    </view>
    <view class="card slider"><text>强度 {{ intensity }} / 10</text><slider min="1" max="10" :value="intensity" activeColor="#e9785f" @change="intensity=$event.detail.value" /></view>
    <view class="primary-btn" @tap="submit">保存记录</view>
  </view>
</template>
<style scoped lang="scss">.note-card{padding:28rpx;margin:28rpx 0 8rpx}.label{display:block;color:#81776c;font-size:24rpx;margin-bottom:16rpx}input{height:80rpx;padding:0 22rpx;border-radius:24rpx;background:rgba(255,250,241,.9);font-size:30rpx}.moods{display:grid;grid-template-columns:1fr 1fr;gap:22rpx;margin:36rpx 0}.mood{height:180rpx;border-radius:44rpx;background:rgba(255,250,241,.72);padding:28rpx;box-shadow:0 18rpx 44rpx rgba(58,44,28,.1)}.mood text{font-size:52rpx;display:block;margin-bottom:22rpx}.mood b{font-size:34rpx}.active{background:#2f3d4e;color:#fff7e8;transform:rotate(-1deg)}.slider{padding:30rpx;margin-bottom:30rpx}</style>
