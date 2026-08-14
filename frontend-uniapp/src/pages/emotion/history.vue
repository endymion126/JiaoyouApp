<script setup>
import { ref, onMounted } from 'vue'
import { apiRequest } from '../../common/api'
const summary = ref({ values:[4,6,5,8,7,4,6], days:['一','二','三','四','五','六','日'], insight:'你最容易在工作日晚上感到疲惫。' })
onMounted(async()=>{ summary.value = await apiRequest('/api/v1/emotions/summary') })
function goCheckin(){ uni.navigateTo({ url:'/pages/emotion/checkin' }) }
</script>
<template><view class="page"><view class="top-title">本周回看<text class="main">你已经很努力了</text></view><view class="card chart"><view class="bars"><view v-for="(v,i) in summary.values" :key="i" class="bar" :style="{height:(v*24)+'rpx'}"><text>{{ summary.days[i] }}</text></view></view></view><view class="card insight"><b>小晴观察</b><text>{{ summary.insight }}</text></view><view class="primary-btn" @tap="goCheckin">记录今天</view></view></template>
<style scoped lang="scss">.chart{padding:34rpx;margin:34rpx 0}.bars{height:330rpx;display:flex;align-items:flex-end;gap:18rpx}.bar{flex:1;border-radius:999rpx 999rpx 18rpx 18rpx;background:linear-gradient(180deg,#f6b85a,#e9785f);position:relative}.bar:nth-child(2n){background:linear-gradient(180deg,#83b8b5,#7c9b79)}.bar text{position:absolute;bottom:-42rpx;left:50%;transform:translateX(-50%);color:#81776c}.insight{padding:32rpx;background:#2f3d4e;color:#fff7e8;margin-bottom:28rpx}.insight b{display:block;margin-bottom:12rpx}.insight text{color:rgba(255,247,232,.76);line-height:1.6}</style>
