<script setup>
function goDevice(){ uni.navigateTo({ url:'/pages/device/list' }) }
function goPrivacy(){ uni.navigateTo({ url:'/pages/profile/privacy' }) }
</script>
<template><view class="page"><view class="top-title">我的<text class="main">小晴陪伴空间</text></view><view class="card item"><b>当前套餐</b><text>免费版 · 今日文本 10 次 / 语音 3 分钟</text></view><view class="card item" @tap="goPrivacy"><b>隐私设置</b><text>按天查看、删除历史聊天记录</text></view><view class="card item" @tap="goDevice"><b>设备与家属</b><text>管理小暖灯设备和授权范围</text></view><view class="card item"><b>后台准备</b><text>用户信息、使用情况、未来付费权益</text></view></view></template>
<style scoped lang="scss">.item{padding:32rpx;margin:24rpx 0}.item b{display:block;font-size:34rpx;margin-bottom:10rpx}.item text{color:#81776c;line-height:1.6}</style>
