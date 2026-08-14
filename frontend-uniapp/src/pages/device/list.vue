<script setup>
import { ref, onMounted } from 'vue'
import { apiRequest } from '../../common/api'

const devices = ref([])
const code = ref('')
const name = ref('小暖设备')
const loading = ref(false)

async function loadDevices() {
  devices.value = await apiRequest('/api/v1/devices')
}

onMounted(loadDevices)

function goHistory(device) {
  const deviceId = device.deviceId || ""
  const displayName = device.name || "设备聊天记录"
  uni.navigateTo({ url: "/pages/device/chat-history?deviceId=" + encodeURIComponent(deviceId) + "&name=" + encodeURIComponent(displayName) })
}

async function bindDevice() {
  const normalizedCode = String(code.value || '').trim()
  if (!/^\d{6}$/.test(normalizedCode)) {
    uni.showToast({ title: '请输入 6 位验证码', icon: 'none' })
    return
  }
  loading.value = true
  try {
    await apiRequest('/api/v1/devices/bind', {
      method: 'POST',
      data: { code: normalizedCode, name: name.value }
    })
    code.value = ''
    uni.showToast({ title: '绑定成功', icon: 'success' })
    await loadDevices()
  } catch (error) {
    uni.showToast({ title: error.message || '绑定失败', icon: 'none' })
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <view class="page">
    <view class="device-hero">
      <text>连接你的小暖灯设备</text>
      <view>让 ESP32 使用小晴后端和语音服务，完成账号绑定后即可语音聊天。</view>
    </view>

    <view class="card bind-card">
      <text class="card-title">输入设备验证码</text>
      <view class="hint">设备首次联网后会通过屏幕或语音提示 6 位验证码，10 分钟内有效。</view>
      <input v-model="code" class="code-input" type="number" maxlength="6" placeholder="例如 123456" />
      <input v-model="name" class="name-input" placeholder="设备名称，例如 客厅小暖灯" />
      <button class="primary-btn bind-btn" :loading="loading" @tap="bindDevice">绑定设备</button>
    </view>

    <view class="section-title">已绑定设备</view>
    <view v-if="!devices.length" class="empty card">暂无绑定设备，请先输入验证码完成绑定。</view>
    <view v-for="device in devices" :key="device.id" class="card device">
      <text class="dot"></text>
      <view class="device-info">
        <b>{{ device.name }}</b>
        <text>{{ device.status }} · 固件 {{ device.firmware || '未知' }}</text>
        <text class="device-id">{{ device.deviceId || 'demo-device' }}</text>
      </view>
      <view class="history-link" @tap="goHistory(device)">聊天记录</view>
    </view>
  </view>
</template>

<style scoped lang="scss">
.device-hero{min-height:300rpx;border-radius:50rpx;background:linear-gradient(145deg,#2f3d4e,#617084);color:#fff7e8;padding:40rpx;margin-bottom:24rpx;box-shadow:0 28rpx 70rpx rgba(47,61,78,.24)}
.device-hero text{font-size:44rpx;font-weight:900;display:block;margin-bottom:18rpx}
.device-hero view{color:rgba(255,247,232,.75);line-height:1.7}
.bind-card{padding:30rpx;margin-bottom:28rpx}
.card-title{display:block;font-size:32rpx;font-weight:900;margin-bottom:12rpx;color:#3f352c}
.hint{font-size:25rpx;line-height:1.6;color:#81776c;margin-bottom:24rpx}
.code-input,.name-input{height:88rpx;background:#fff7ec;border-radius:24rpx;padding:0 24rpx;margin-bottom:18rpx;font-size:30rpx;color:#3f352c}
.code-input{font-size:42rpx;letter-spacing:8rpx;font-weight:900;text-align:center}
.bind-btn{margin-top:6rpx}
.section-title{font-size:30rpx;font-weight:900;color:#3f352c;margin:24rpx 0 18rpx}
.empty{padding:28rpx;color:#81776c;line-height:1.6}
.device{padding:28rpx;display:flex;gap:22rpx;align-items:center;margin-bottom:20rpx}
.device-info{flex:1}
.history-link{flex-shrink:0;align-self:center;padding:12rpx 22rpx;border-radius:999rpx;background:rgba(233,120,95,.12);color:#e9785f;font-size:24rpx;font-weight:800}
.dot{width:22rpx;height:22rpx;border-radius:50%;background:#77b47b;box-shadow:0 0 0 12rpx rgba(119,180,123,.14)}
.device b{display:block;font-size:30rpx;color:#3f352c}
.device text{display:block;color:#81776c;margin-top:8rpx}
.device-id{font-size:22rpx;color:#aaa}
</style>
