#!/usr/bin/env python3
"""
edge-tts 网络连通性和流式生成测试脚本
测试场景：
1. edge-tts WebSocket 连接
2. 流式音频生成
3. ffmpeg 子进程
4. opus-stream 端点完整流程
"""
import asyncio
import sys
import time
import subprocess
import httpx
from pathlib import Path

# 测试参数
TEST_TEXT = "你好，这是一个测试。"
TEST_VOICE = "zh-CN-XiaoxiaoNeural"
WORKER_URL = "http://localhost:8091"


async def test_edge_tts_connection():
    """测试1: edge-tts WebSocket 连接"""
    print("\n" + "="*60)
    print("测试1: edge-tts WebSocket 连接")
    print("="*60)
    try:
        import edge_tts
        print(f"  目标: wss://speech.platform.bing.com/")
        print(f"  文本: {TEST_TEXT}")
        print(f"  语音: {TEST_VOICE}")
        
        start = time.time()
        communicate = edge_tts.Communicate(TEST_TEXT, voice=TEST_VOICE)
        
        chunk_count = 0
        total_bytes = 0
        first_chunk_time = None
        
        async for chunk in communicate.stream():
            if chunk["type"] == "audio":
                chunk_count += 1
                total_bytes += len(chunk["data"])
                if first_chunk_time is None:
                    first_chunk_time = time.time() - start
        
        elapsed = time.time() - start
        print(f"  ✅ 成功")
        print(f"     首包延迟: {first_chunk_time*1000:.0f}ms")
        print(f"     总耗时: {elapsed*1000:.0f}ms")
        print(f"     音频块数: {chunk_count}")
        print(f"     总字节数: {total_bytes}")
        return True
    except Exception as e:
        print(f"  ❌ 失败: {type(e).__name__}: {e}")
        return False


async def test_ffmpeg_conversion():
    """测试2: ffmpeg 子进程"""
    print("\n" + "="*60)
    print("测试2: ffmpeg MP3 → PCM 转换")
    print("="*60)
    try:
        import edge_tts
        
        # 先生成一小段 MP3
        communicate = edge_tts.Communicate(TEST_TEXT, voice=TEST_VOICE)
        mp3_data = bytearray()
        async for chunk in communicate.stream():
            if chunk["type"] == "audio":
                mp3_data.extend(chunk["data"])
                if len(mp3_data) > 50000:  # 取前 50KB 测试
                    break
        
        print(f"  MP3 数据: {len(mp3_data)} bytes")
        
        # 启动 ffmpeg
        start = time.time()
        proc = await asyncio.create_subprocess_exec(
            "ffmpeg", "-hide_banner", "-loglevel", "error",
            "-i", "pipe:0",
            "-f", "s16le", "-ar", "16000", "-ac", "1",
            "pipe:1",
            stdin=asyncio.subprocess.PIPE,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
        )
        
        # 喂入 MP3 数据
        proc.stdin.write(mp3_data)
        proc.stdin.close()
        
        # 读取 PCM 输出
        pcm_data = await proc.stdout.read()
        await proc.wait()
        stderr = await proc.stderr.read()
        
        elapsed = time.time() - start
        
        if proc.returncode != 0:
            print(f"  ❌ ffmpeg 返回码: {proc.returncode}")
            print(f"     stderr: {stderr.decode()}")
            return False
        
        print(f"  ✅ 成功")
        print(f"     耗时: {elapsed*1000:.0f}ms")
        print(f"     PCM 数据: {len(pcm_data)} bytes")
        print(f"     采样率: 16000Hz, 位深: 16bit, 通道: 1")
        print(f"     时长: {len(pcm_data) / (16000 * 2):.2f}s")
        return True
    except Exception as e:
        print(f"  ❌ 失败: {type(e).__name__}: {e}")
        return False


async def test_opus_encoding():
    """测试3: opuslib_next 编码"""
    print("\n" + "="*60)
    print("测试3: opuslib_next Opus 编码")
    print("="*60)
    try:
        import opuslib_next
        import numpy as np
        
        # 生成测试 PCM 数据（16000Hz, 60ms = 960 samples）
        frame_size = 960
        pcm = np.sin(np.linspace(0, 2*np.pi*440, frame_size)) * 0.1
        pcm_bytes = (pcm * 32767).astype(np.int16).tobytes()
        
        start = time.time()
        encoder = opuslib_next.Encoder(16000, 1, opuslib_next.APPLICATION_AUDIO)
        frame = encoder.encode(pcm_bytes, frame_size)
        elapsed = time.time() - start
        
        print(f"  ✅ 成功")
        print(f"     编码耗时: {elapsed*1000:.2f}ms")
        print(f"     PCM 输入: {len(pcm_bytes)} bytes")
        print(f"     Opus 输出: {len(frame)} bytes")
        print(f"     压缩比: {len(pcm_bytes)/len(frame):.1f}x")
        return True
    except Exception as e:
        print(f"  ❌ 失败: {type(e).__name__}: {e}")
        return False


async def test_worker_opus_stream():
    """测试4: speech-worker /internal/speech/tts/opus-stream 端点"""
    print("\n" + "="*60)
    print("测试4: speech-worker opus-stream 端点")
    print("="*60)
    try:
        print(f"  目标: {WORKER_URL}/internal/speech/tts/opus-stream")
        
        payload = {
            "text": TEST_TEXT,
            "voice": TEST_VOICE,
            "sampleRate": 16000,
            "channels": 1,
            "frameDurationMs": 60,
        }
        
        start = time.time()
        async with httpx.AsyncClient(timeout=30.0) as client:
            async with client.stream("POST", f"{WORKER_URL}/internal/speech/tts/opus-stream", json=payload) as resp:
                print(f"  HTTP 状态: {resp.status_code}")
                
                if resp.status_code != 200:
                    body = await resp.aread()
                    print(f"  ❌ 失败: {body.decode()}")
                    return False
                
                frame_count = 0
                total_bytes = 0
                first_frame_time = None
                
                async for line in resp.aiter_lines():
                    if not line.strip():
                        continue
                    import json
                    data = json.loads(line)
                    
                    if "frame" in data:
                        frame_count += 1
                        frame_bytes = len(data["frame"])
                        total_bytes += frame_bytes
                        if first_frame_time is None:
                            first_frame_time = time.time() - start
                    elif data.get("done"):
                        break
        
        elapsed = time.time() - start
        print(f"  ✅ 成功")
        print(f"     首帧延迟: {first_frame_time*1000:.0f}ms")
        print(f"     总耗时: {elapsed*1000:.0f}ms")
        print(f"     Opus 帧数: {frame_count}")
        print(f"     总字节数: {total_bytes}")
        print(f"     预估时长: {frame_count * 60}ms")
        return True
    except httpx.ConnectError as e:
        print(f"  ❌ 连接失败: speech-worker 未启动或端口不对")
        print(f"     错误: {e}")
        return False
    except Exception as e:
        print(f"  ❌ 失败: {type(e).__name__}: {e}")
        import traceback
        traceback.print_exc()
        return False


async def test_concurrent_streams():
    """测试5: 并发流式请求（压力测试）"""
    print("\n" + "="*60)
    print("测试5: 并发流式请求 (3个并发)")
    print("="*60)
    try:
        texts = [
            "今天天气真不错",
            "我想去海边散步",
            "你喜欢吃什么水果",
        ]
        
        async def single_request(idx, text):
            payload = {
                "text": text,
                "voice": TEST_VOICE,
                "sampleRate": 16000,
                "channels": 1,
                "frameDurationMs": 60,
            }
            start = time.time()
            async with httpx.AsyncClient(timeout=30.0) as client:
                async with client.stream("POST", f"{WORKER_URL}/internal/speech/tts/opus-stream", json=payload) as resp:
                    if resp.status_code != 200:
                        return idx, False, time.time() - start, 0
                    frame_count = 0
                    async for line in resp.aiter_lines():
                        if not line.strip():
                            continue
                        import json
                        data = json.loads(line)
                        if "frame" in data:
                            frame_count += 1
                        elif data.get("done"):
                            break
                    return idx, True, time.time() - start, frame_count
        
        start = time.time()
        tasks = [single_request(i, text) for i, text in enumerate(texts)]
        results = await asyncio.gather(*tasks, return_exceptions=True)
        total_elapsed = time.time() - start
        
        success_count = 0
        for r in results:
            if isinstance(r, Exception):
                print(f"  ❌ 请求异常: {r}")
                continue
            idx, ok, elapsed, frames = r
            status = "✅" if ok else "❌"
            print(f"  {status} 请求{idx}: {elapsed*1000:.0f}ms, {frames}帧")
            if ok:
                success_count += 1
        
        print(f"  总耗时: {total_elapsed*1000:.0f}ms")
        print(f"  成功率: {success_count}/{len(texts)}")
        return success_count == len(texts)
    except Exception as e:
        print(f"  ❌ 失败: {type(e).__name__}: {e}")
        return False


async def main():
    print("\n" + "="*60)
    print("edge-tts 网络连通性和长连接稳定性测试")
    print("="*60)
    
    results = {}
    
    # 测试1: edge-tts 连接
    results["edge-tts连接"] = await test_edge_tts_connection()
    
    # 测试2: ffmpeg 转换
    results["ffmpeg转换"] = await test_ffmpeg_conversion()
    
    # 测试3: opus 编码
    results["opus编码"] = await test_opus_encoding()
    
    # 测试4: worker 端点
    results["worker端点"] = await test_worker_opus_stream()
    
    # 测试5: 并发请求
    if results["worker端点"]:
        results["并发请求"] = await test_concurrent_streams()
    
    # 汇总
    print("\n" + "="*60)
    print("测试汇总")
    print("="*60)
    for name, ok in results.items():
        status = "✅ 通过" if ok else "❌ 失败"
        print(f"  {status}: {name}")
    
    failed = sum(1 for ok in results.values() if not ok)
    if failed == 0:
        print(f"\n🎉 全部通过 ({len(results)}/{len(results)})")
        return 0
    else:
        print(f"\n⚠️  失败 {failed}/{len(results)}")
        return 1


if __name__ == "__main__":
    exit_code = asyncio.run(main())
    sys.exit(exit_code)
