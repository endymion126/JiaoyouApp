<script setup>
import { ref } from 'vue'
import { apiRequest } from '../../common/api'

const selectedDate = ref(formatDate(new Date()))
const loading = ref(false)
const memoryLoading = ref(false)
const history = ref({ date: selectedDate.value, messageCount: 0, messages: [] })
const memoryData = ref({ memoryEnabled: true, memories: [] })

function formatDate(date) {
  const year = date.getFullYear()
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const day = String(date.getDate()).padStart(2, '0')
  return year + '-' + month + '-' + day
}

function roleLabel(role) {
  return role === 'ASSISTANT' ? '小晴' : '我'
}

function memoryTypeLabel(type) {
  const labels = {
    PERSONALITY: '性格倾向',
    STYLE: '沟通偏好',
    LIFE: '生活情况',
    TRIGGER: '情绪触发',
    COMFORT_METHOD: '安抚方式',
    BOUNDARY: '陪伴边界',
    GENERAL: '一般记忆'
  }
  return labels[type] || type || '一般记忆'
}

async function loadHistory() {
  loading.value = true
  try {
    history.value = await apiRequest('/api/v1/chat/history/day?date=' + selectedDate.value + '&source=APP')
  } catch (error) {
    uni.showToast({ title: error.message || '加载失败', icon: 'none' })
  } finally {
    loading.value = false
  }
}

async function loadMemories() {
  memoryLoading.value = true
  try {
    memoryData.value = await apiRequest('/api/v1/user/memories')
  } catch (error) {
    uni.showToast({ title: error.message || '记忆加载失败', icon: 'none' })
  } finally {
    memoryLoading.value = false
  }
}

function onDateChange(event) {
  selectedDate.value = event.detail.value
  loadHistory()
}

async function confirmModal(title, content) {
  return new Promise(resolve => {
    uni.showModal({
      title,
      content,
      confirmText: '删除',
      confirmColor: '#e9785f',
      success: result => resolve(result.confirm)
    })
  })
}

async function deleteHistory() {
  if (!history.value.messageCount) {
    uni.showToast({ title: '当天没有记录', icon: 'none' })
    return
  }
  const confirm = await confirmModal('删除当天聊天？', '将删除 ' + selectedDate.value + ' 的 ' + history.value.messageCount + ' 条聊天记录，删除后不可恢复。')
  if (!confirm) return
  try {
    const result = await apiRequest('/api/v1/chat/history/day?date=' + selectedDate.value + '&source=APP', { method: 'DELETE' })
    history.value = { date: selectedDate.value, messageCount: 0, messages: [] }
    uni.showToast({ title: '已删除' + result.deletedCount + '条', icon: 'success' })
  } catch (error) {
    uni.showToast({ title: error.message || '删除失败', icon: 'none' })
  }
}

async function deleteMemory(memory) {
  const confirm = await confirmModal('删除这条记忆？', '小晴将不再使用这条记忆理解你。')
  if (!confirm) return
  try {
    await apiRequest('/api/v1/user/memories/' + memory.id, { method: 'DELETE' })
    await loadMemories()
    uni.showToast({ title: '已删除', icon: 'success' })
  } catch (error) {
    uni.showToast({ title: error.message || '删除失败', icon: 'none' })
  }
}

async function deleteAllMemories() {
  if (!memoryData.value.memories.length) {
    uni.showToast({ title: '暂无长期记忆', icon: 'none' })
    return
  }
  const confirm = await confirmModal('清空长期记忆？', '将删除小晴记住的全部偏好和生活信息，不影响聊天记录。')
  if (!confirm) return
  try {
    const result = await apiRequest('/api/v1/user/memories', { method: 'DELETE' })
    await loadMemories()
    uni.showToast({ title: '已删除' + result.deletedCount + '条', icon: 'success' })
  } catch (error) {
    uni.showToast({ title: error.message || '清空失败', icon: 'none' })
  }
}

loadHistory()
loadMemories()
</script>
<template>
  <view class="page privacy-page">
    <view class="top-title">隐私设置<text class="main">记录与记忆都可管理</text></view>

    <view class="section-title">小晴记住了什么</view>
    <view class="memory-head card">
      <view><b>{{ memoryData.memories.length }}</b><text>条长期记忆</text></view>
      <view class="mini-action" @tap="loadMemories">{{ memoryLoading ? '刷新中' : '刷新' }}</view>
      <view class="mini-action danger-text" @tap="deleteAllMemories">清空</view>
    </view>
    <view v-if="!memoryData.memories.length" class="empty small">还没有长期记忆。多聊几次后，小晴会记住你的沟通偏好和生活情况。</view>
    <view v-for="memory in memoryData.memories" :key="memory.id" class="memory-card">
      <view class="memory-top"><text>{{ memoryTypeLabel(memory.memoryType) }}</text><text>置信度 {{ memory.confidence }}</text></view>
      <view class="memory-value">{{ memory.memoryValue }}</view>
      <view class="memory-bottom"><text>{{ memory.updatedAt }}</text><text class="delete" @tap="deleteMemory(memory)">删除</text></view>
    </view>

    <view class="section-title history-title">聊天记录按天管理</view>
    <view class="card day-card">
      <view>
        <text class="label">选择日期</text>
        <picker mode="date" :value="selectedDate" @change="onDateChange">
          <view class="date-picker">{{ selectedDate }}</view>
        </picker>
      </view>
      <view class="count"><b>{{ history.messageCount }}</b><text>条记录</text></view>
    </view>
    <view class="actions">
      <view class="action refresh" @tap="loadHistory">{{ loading ? '加载中...' : '刷新查看' }}</view>
      <view class="action danger" @tap="deleteHistory">删除当天</view>
    </view>
    <view v-if="!history.messages.length" class="empty">这一天还没有保存聊天记录</view>
    <view v-for="item in history.messages" :key="item.id" class="record" :class="item.role === 'ASSISTANT' ? 'assistant' : 'user'">
      <view class="meta"><text>{{ roleLabel(item.role) }}</text><text>{{ item.createdAt }}</text></view>
      <view class="content">{{ item.content }}</view>
    </view>
  </view>
</template>
<style scoped lang="scss">.section-title{font-size:30rpx;font-weight:900;color:#2f3d4e;margin:26rpx 0 16rpx}.history-title{margin-top:42rpx}.memory-head{display:flex;align-items:center;gap:16rpx;padding:28rpx;margin-bottom:18rpx}.memory-head b{display:block;font-size:42rpx;color:#e9785f}.memory-head text{font-size:23rpx;color:#81776c}.mini-action{margin-left:auto;padding:14rpx 22rpx;border-radius:999rpx;background:#83b8b5;color:#fff;font-size:24rpx;font-weight:800}.mini-action+.mini-action{margin-left:0}.danger-text{background:#e9785f}.memory-card{padding:26rpx 28rpx;margin:18rpx 0;border-radius:32rpx;background:rgba(255,250,241,.86);box-shadow:0 16rpx 38rpx rgba(58,44,28,.08)}.memory-top,.memory-bottom{display:flex;justify-content:space-between;gap:18rpx;color:#81776c;font-size:22rpx}.memory-top text:first-child{color:#e9785f;font-weight:900}.memory-value{font-size:28rpx;line-height:1.65;margin:16rpx 0;color:#2f3d4e}.delete{color:#e9785f;font-weight:900}.day-card{display:flex;justify-content:space-between;align-items:center;padding:32rpx;margin:28rpx 0}.label{display:block;color:#81776c;font-size:24rpx;margin-bottom:12rpx}.date-picker{display:inline-flex;padding:18rpx 28rpx;border-radius:24rpx;background:#2f3d4e;color:#fff7e8;font-weight:800}.count{text-align:right}.count b{display:block;font-size:46rpx;color:#e9785f}.count text{color:#81776c;font-size:24rpx}.actions{display:flex;gap:18rpx;margin-bottom:26rpx}.action{flex:1;height:82rpx;line-height:82rpx;text-align:center;border-radius:28rpx;color:#fff;font-weight:800}.refresh{background:#83b8b5}.danger{background:#e9785f}.empty{text-align:center;color:#81776c;padding:80rpx 0;line-height:1.6}.empty.small{padding:32rpx 20rpx}.record{padding:26rpx 28rpx;margin:18rpx 0;border-radius:32rpx;background:rgba(255,250,241,.82);box-shadow:0 16rpx 38rpx rgba(58,44,28,.08)}.record.user{background:#2f3d4e;color:#fff7e8}.meta{display:flex;justify-content:space-between;gap:20rpx;margin-bottom:12rpx;font-size:22rpx;opacity:.72}.content{font-size:28rpx;line-height:1.6;white-space:pre-wrap}</style>
