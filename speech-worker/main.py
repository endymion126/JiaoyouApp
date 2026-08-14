import asyncio
import base64
import json
import logging
import os
import math
import shutil
import subprocess
import tempfile
import time
import uuid
import wave
from contextlib import asynccontextmanager
from pathlib import Path
from typing import List, Optional

import edge_tts
import opuslib_next
import numpy as np
from fastapi import FastAPI, File, HTTPException, UploadFile
from fastapi.responses import FileResponse, StreamingResponse
from pydantic import BaseModel, Field

from opus_codec import base64_to_frames, decode_opus_frames_to_wav_bytes, decode_opus_frames_to_wav_with_energy, frames_to_base64, audio_file_to_opus_frames

os.environ.setdefault("HF_HUB_OFFLINE", "1")

logger = logging.getLogger("emotion-speech-worker")
logging.basicConfig(level=os.getenv("LOG_LEVEL", "INFO"))


def safe_create_temp_file(suffix: str = ".tmp", dir: Optional[Path] = None) -> Path:
    """跨平台安全创建临时文件"""
    if dir is None:
        dir = Path(tempfile.gettempdir())
    filename = f"temp-{uuid.uuid4().hex}{suffix}"
    temp_path = dir / filename
    temp_path.touch()
    return temp_path


def safe_delete_file(path: Path) -> bool:
    """跨平台安全删除文件"""
    try:
        if path.exists():
            for attempt in range(3):
                try:
                    path.unlink(missing_ok=True)
                    return True
                except PermissionError:
                    if attempt < 2:
                        time.sleep(0.1)
                    else:
                        raise
        return True
    except Exception as exc:
        logger.warning("file_delete_failed path=%s error=%s", path, exc)
        return False



OUTPUT_DIR = Path(os.getenv("SPEECH_OUTPUT_DIR", tempfile.gettempdir())) / "emotion-speech"
OUTPUT_DIR.mkdir(parents=True, exist_ok=True)
BASE_DIR = Path(__file__).resolve().parent
MODEL_DIR = Path(os.getenv("WHISPER_MODEL_DIR", BASE_DIR / "models"))
MODEL_DIR.mkdir(parents=True, exist_ok=True)
WHISPER_MODEL_NAME = os.getenv("WHISPER_MODEL", "base")
WHISPER_LANGUAGE = os.getenv("WHISPER_LANGUAGE", "zh")
EDGE_TTS_VOICE = os.getenv("EDGE_TTS_VOICE", "zh-CN-XiaoxiaoNeural")
PRELOAD_WHISPER = os.getenv("PRELOAD_WHISPER", "true").lower() != "false"
WHISPER_BEAM_SIZE = int(os.getenv("WHISPER_BEAM_SIZE", "5"))
WHISPER_DEVICE_BEAM_SIZE = int(os.getenv("WHISPER_DEVICE_BEAM_SIZE", "1"))
ASR_SILENCE_RMS = float(os.getenv("ASR_SILENCE_RMS", "100"))
_whisper_model = None
_whisper_error = None


@asynccontextmanager
async def lifespan(app: FastAPI):
    if PRELOAD_WHISPER:
        logger.info("preloading faster-whisper model=%s model_dir=%s", WHISPER_MODEL_NAME, MODEL_DIR)
        await asyncio.to_thread(get_whisper_model)
        if _whisper_model:
            logger.info("faster-whisper model ready model=%s model_dir=%s", WHISPER_MODEL_NAME, MODEL_DIR)
        else:
            logger.warning("faster-whisper model unavailable, fallback ASR enabled: %s", _whisper_error)
    yield


app = FastAPI(title="Emotion Speech Worker", version="0.1.0", lifespan=lifespan)


class TtsRequest(BaseModel):
    text: str = Field(min_length=1, max_length=1200)
    voice: Optional[str] = None
    rate: str = "+0%"
    volume: str = "+0%"


class OpusFramesAsrRequest(BaseModel):
    frames: List[str] = Field(min_length=1)
    sampleRate: int = 16000
    channels: int = 1
    frameDurationMs: int = 60
    language: Optional[str] = None


class OpusFramesTtsRequest(TtsRequest):
    sampleRate: int = 16000
    channels: int = 1
    frameDurationMs: int = 60


def encode_to_mp3(input_path: Path, output_path: Path) -> bool:
    if not shutil.which("ffmpeg"):
        return False
    try:
        subprocess.run(
            ["ffmpeg", "-y", "-loglevel", "error", "-i", str(input_path), str(output_path)],
            check=True,
        )
        return output_path.exists() and output_path.stat().st_size > 0
    except Exception as exc:
        logger.warning("mp3_encode_failed input=%s error=%s", input_path, exc)
        return False


def create_macos_say_mp3(text: str, output_path: Path) -> bool:
    if not shutil.which("say"):
        return False
    aiff_path = output_path.with_suffix(".aiff")
    try:
        subprocess.run(["say", "-v", "Tingting", "-o", str(aiff_path), text], check=True)
        return encode_to_mp3(aiff_path, output_path)
    except Exception as exc:
        logger.warning("macos_say_failed error=%s", exc)
        return False
    finally:
        try:
            aiff_path.unlink()
        except FileNotFoundError:
            pass


def create_fallback_mp3(output_path: Path) -> bool:
    """Create a short playable MP3 when edge-tts is temporarily unavailable."""
    sample_rate = 24000
    duration_seconds = 0.7
    samples = int(sample_rate * duration_seconds)
    wav_path = output_path.with_suffix(".wav")
    with wave.open(str(wav_path), "wb") as wav_file:
        wav_file.setnchannels(1)
        wav_file.setsampwidth(2)
        wav_file.setframerate(sample_rate)
        frames = bytearray()
        for index in range(samples):
            envelope = max(0.0, 1.0 - index / samples)
            value = int(12000 * envelope * math.sin(2 * math.pi * 520 * index / sample_rate))
            frames.extend(value.to_bytes(2, byteorder="little", signed=True))
        wav_file.writeframes(bytes(frames))

    try:
        return encode_to_mp3(wav_path, output_path)
    finally:
        try:
            wav_path.unlink()
        except FileNotFoundError:
            pass


def get_whisper_model():
    global _whisper_error, _whisper_model
    if _whisper_model is None:
        try:
            from faster_whisper import WhisperModel
            _whisper_model = WhisperModel(
                WHISPER_MODEL_NAME,
                device="cpu",
                compute_type="int8",
                download_root=str(MODEL_DIR),
            )
            _whisper_error = None
        except Exception as exc:
            _whisper_error = str(exc)
            _whisper_model = False
    return _whisper_model


def transcribe_audio_file(audio_path: Path, started: float, provider_suffix: str = "", beam_size: int = None):
    model = get_whisper_model()
    segment_count = 0
    if model:
        try:
            effective_beam_size = WHISPER_BEAM_SIZE if beam_size is None else beam_size
            segments, info = model.transcribe(
                str(audio_path),
                language=WHISPER_LANGUAGE,
                condition_on_previous_text=False,
                vad_filter=True,
                beam_size=effective_beam_size,
                best_of=1,
                without_timestamps=True,
            )
            segment_texts = []
            for segment in segments:
                segment_count += 1
                segment_texts.append(segment.text)
            text = "".join(segment_texts).strip()
            language = getattr(info, "language", WHISPER_LANGUAGE)
            provider = "faster-whisper" + provider_suffix
        except Exception as exc:
            logger.warning("asr_transcribe_failed path=%s error=%s", audio_path, exc)
            return {
                "text": "",
                "language": WHISPER_LANGUAGE,
                "provider": "invalid-audio" + provider_suffix,
                "message": "录音文件格式无法解码，请在真机测试并重新录音",
                "segmentCount": segment_count,
                "filename": audio_path.name,
                "latencyMs": int((time.time() - started) * 1000),
            }
    else:
        text = "我今天有点烦，但又说不清是为什么。"
        language = WHISPER_LANGUAGE
        provider = "fallback" + provider_suffix

    message = None
    if not text:
        message = "没有识别到有效语音，请确认麦克风权限、录音时长和环境音量"
        logger.warning("asr_empty_text provider=%s segments=%s path=%s", provider, segment_count, audio_path)

    return {
        "text": text,
        "language": language,
        "provider": provider,
        "message": message,
        "segmentCount": segment_count,
        "filename": audio_path.name,
        "latencyMs": int((time.time() - started) * 1000),
    }


def detect_audio_format(audio_bytes: bytes, suffix: str) -> str:
    if audio_bytes.startswith(b"ID3") or (len(audio_bytes) > 2 and audio_bytes[0] == 0xFF and (audio_bytes[1] & 0xE0) == 0xE0):
        return "mp3"
    if audio_bytes.startswith(b"RIFF") and b"WAVE" in audio_bytes[:16]:
        return "wav"
    if len(audio_bytes) > 12 and audio_bytes[4:8] == b"ftyp":
        return "mp4/aac"
    if len(audio_bytes) > 2 and audio_bytes[0] == 0xFF and (audio_bytes[1] & 0xF0) == 0xF0:
        return "aac/adts"
    if suffix.lower() in {".aac", ".m4a", ".mp3", ".wav"}:
        return "unknown-" + suffix.lower().lstrip(".")
    return "unknown"


def check_opus_ready():
    try:
        import opuslib_next
        encoder = opuslib_next.Encoder(16000, 1, opuslib_next.APPLICATION_AUDIO)
        decoder = opuslib_next.Decoder(16000, 1)
        packet = encoder.encode(b"\x00\x00" * 960, 960)
        decoded = decoder.decode(packet, 960)
        return len(packet) > 0 and len(decoded) == 1920, None
    except Exception as exc:
        return False, str(exc)


@app.get("/internal/speech/health")
def health():
    opus_ready, opus_error = check_opus_ready()
    return {
        "status": "UP",
        "worker": "emotion-speech-worker",
        "whisperModel": WHISPER_MODEL_NAME,
        "whisperModelDir": str(MODEL_DIR),
        "whisperPreload": PRELOAD_WHISPER,
        "whisperReady": bool(_whisper_model),
        "whisperError": _whisper_error,
        "edgeVoice": EDGE_TTS_VOICE,
        "opusReady": opus_ready,
        "opusError": opus_error,
    }


class VadRequest(BaseModel):
    frames: List[str] = Field(default_factory=list)
    sampleRate: int = 16000
    channels: int = 1
    frameDurationMs: int = 60
    threshold: float = 250.0


@app.post("/internal/speech/vad")
async def vad(req: VadRequest):
    frames = base64_to_frames(req.frames)
    if not frames:
        return {"voice": False, "maxRms": 0.0, "frameCount": 0, "threshold": req.threshold}
    decoder = opuslib_next.Decoder(req.sampleRate, req.channels)
    frame_size = int(req.sampleRate * req.frameDurationMs / 1000)
    max_rms = 0.0
    voice = False
    for frame in frames:
        if not frame:
            continue
        pcm = decoder.decode(frame, frame_size)
        arr = np.frombuffer(pcm, dtype=np.int16).astype(np.float32)
        if arr.size == 0:
            continue
        rms = float(np.sqrt(np.mean(arr * arr)))
        if rms > max_rms:
            max_rms = rms
        if rms >= req.threshold:
            voice = True
    logger.info("vad frames=%s voice=%s maxRms=%.1f threshold=%.1f", len(frames), voice, max_rms, req.threshold)
    return {"voice": voice, "maxRms": round(max_rms, 1), "frameCount": len(frames), "threshold": req.threshold}

@app.post("/internal/speech/asr")
async def asr(file: UploadFile = File(...)):
    started = time.time()
    suffix = Path(file.filename or "audio.wav").suffix or ".wav"
    audio_path = OUTPUT_DIR / f"asr-{uuid.uuid4().hex}{suffix}"
    audio_bytes = await file.read()
    audio_path.write_bytes(audio_bytes)
    audio_format = detect_audio_format(audio_bytes, suffix)
    logger.info("asr_audio_received filename=%s bytes=%s format=%s path=%s", file.filename, len(audio_bytes), audio_format, audio_path)

    if len(audio_bytes) < 512:
        return {
            "text": "",
            "language": WHISPER_LANGUAGE,
            "provider": "invalid-audio",
            "message": "录音文件过小，请按住说话至少1秒后再松开",
            "audioBytes": len(audio_bytes),
            "audioFormat": audio_format,
            "segmentCount": 0,
            "filename": audio_path.name,
            "latencyMs": int((time.time() - started) * 1000),
        }

    result = await asyncio.to_thread(transcribe_audio_file, audio_path, started)
    result["audioBytes"] = len(audio_bytes)
    result["audioFormat"] = audio_format
    return result


@app.post("/internal/speech/asr/opus-frames")
async def asr_opus_frames(request: OpusFramesAsrRequest):
    started = time.time()
    if request.sampleRate != 16000 or request.channels != 1:
        raise HTTPException(status_code=400, detail="ESP32 Opus ASR only supports 16000Hz mono audio")
    frames = base64_to_frames(request.frames)
    if not frames:
        raise HTTPException(status_code=400, detail="empty opus frames")
    wav_bytes, max_rms, decoded_frames = decode_opus_frames_to_wav_with_energy(frames, request.sampleRate, request.channels, request.frameDurationMs)
    wav_path = OUTPUT_DIR / f"asr-opus-{uuid.uuid4().hex}.wav"
    wav_path.write_bytes(wav_bytes)
    if max_rms < ASR_SILENCE_RMS:
        logger.info("asr_silence_skipped frames=%s maxRms=%.1f threshold=%.1f", decoded_frames, max_rms, ASR_SILENCE_RMS)
        return {
            "text": "",
            "language": WHISPER_LANGUAGE,
            "provider": "silence-skipped-opus",
            "message": None,
            "segmentCount": 0,
            "filename": wav_path.name,
            "latencyMs": int((time.time() - started) * 1000),
            "audioFormat": "opus/frames",
            "frameCount": len(frames),
            "sampleRate": request.sampleRate,
            "channels": request.channels,
            "frameDurationMs": request.frameDurationMs,
            "maxRms": round(max_rms, 1),
        }
    result = await asyncio.to_thread(transcribe_audio_file, wav_path, started, "-opus", WHISPER_DEVICE_BEAM_SIZE)
    result["audioFormat"] = "opus/frames"
    result["frameCount"] = len(frames)
    result["sampleRate"] = request.sampleRate
    result["channels"] = request.channels
    result["frameDurationMs"] = request.frameDurationMs
    result["maxRms"] = round(max_rms, 1)
    return result


class SaveOpusRequest(BaseModel):
    frames: List[str] = Field(default_factory=list)
    sampleRate: int = 16000
    channels: int = 1
    frameDurationMs: int = 60


@app.post("/internal/speech/voice/save-opus")
async def save_opus(request: SaveOpusRequest):
    frames = base64_to_frames(request.frames)
    if not frames:
        raise HTTPException(status_code=400, detail="empty opus frames")
    wav_bytes, max_rms, total = decode_opus_frames_to_wav_with_energy(
        frames, request.sampleRate, request.channels, request.frameDurationMs)
    duration_ms = int(total * request.frameDurationMs)
    filename = f"voice-{uuid.uuid4().hex}.wav"
    (OUTPUT_DIR / filename).write_bytes(wav_bytes)
    logger.info("voice_save_opus frames=%s durationMs=%s file=%s", total, duration_ms, filename)
    return {"filename": filename, "durationMs": duration_ms, "frameCount": total, "audioFormat": "wav", "maxRms": round(max_rms, 1)}


@app.post("/internal/speech/tts")
async def tts(request: TtsRequest):
    started = time.time()
    output_path = OUTPUT_DIR / f"tts-{uuid.uuid4().hex}.mp3"
    voice = request.voice or EDGE_TTS_VOICE
    provider = "edge-tts"
    message = None
    try:
        communicate = edge_tts.Communicate(request.text, voice=voice, rate=request.rate, volume=request.volume)
        await communicate.save(str(output_path))
    except Exception as exc:
        provider = "fallback-tone"
        message = "edge-tts 暂时不可用，已返回本地提示音；请稍后重试或检查网络访问 Bing TTS"
        logger.warning("tts_edge_failed voice=%s error=%s", voice, exc)
        if create_macos_say_mp3(request.text, output_path):
            provider = "macos-say"
            message = "edge-tts 暂时不可用，已使用本机语音兜底生成音频"
        elif not create_fallback_mp3(output_path):
            return {
                "audioUrl": "",
                "filename": "",
                "provider": "edge-tts-error",
                "voice": voice,
                "message": "edge-tts 暂时不可用，且本机没有可用的 ffmpeg 生成兜底音频",
                "latencyMs": int((time.time() - started) * 1000),
                "text": request.text,
            }

    return {
        "audioUrl": f"/internal/speech/files/{output_path.name}",
        "filename": output_path.name,
        "provider": provider,
        "voice": voice,
        "message": message,
        "latencyMs": int((time.time() - started) * 1000),
        "text": request.text,
    }


@app.post("/internal/speech/tts/opus-frames")
async def tts_opus_frames(request: OpusFramesTtsRequest):
    started = time.time()
    if request.sampleRate != 16000 or request.channels != 1:
        raise HTTPException(status_code=400, detail="ESP32 Opus TTS only supports 16000Hz mono audio")
    tts_result = await tts(TtsRequest(text=request.text, voice=request.voice, rate=request.rate, volume=request.volume))
    filename = tts_result.get("filename")
    if not filename:
        return {
            "provider": tts_result.get("provider", "edge-tts-error"),
            "text": request.text,
            "message": tts_result.get("message", "TTS failed"),
            "frames": [],
            "frameCount": 0,
            "latencyMs": int((time.time() - started) * 1000),
        }
    audio_path = OUTPUT_DIR / filename
    try:
        frames, duration_seconds = audio_file_to_opus_frames(audio_path, request.sampleRate, request.channels, request.frameDurationMs)
    except Exception as exc:
        logger.warning("tts_opus_encode_failed filename=%s error=%s", filename, exc)
        raise HTTPException(status_code=500, detail="failed to encode tts audio to opus frames")
    return {
        "provider": str(tts_result.get("provider", "edge-tts")) + "-opus",
        "voice": tts_result.get("voice"),
        "message": tts_result.get("message"),
        "text": request.text,
        "audioParams": {
            "format": "opus",
            "sampleRate": request.sampleRate,
            "channels": request.channels,
            "frameDurationMs": request.frameDurationMs,
        },
        "frames": frames_to_base64(frames),
        "frameCount": len(frames),
        "durationMs": int(duration_seconds * 1000),
        "latencyMs": int((time.time() - started) * 1000),
    }




@app.post("/internal/speech/tts/opus-stream")
async def tts_opus_stream(request: OpusFramesTtsRequest):
    if request.sampleRate != 16000 or request.channels != 1:
        raise HTTPException(status_code=400, detail="ESP32 Opus TTS only supports 16000Hz mono audio")
    voice = request.voice or EDGE_TTS_VOICE
    started = time.time()
    communicate = edge_tts.Communicate(request.text, voice=voice, rate=request.rate, volume=request.volume)

    async def generate():
        frame_size = int(request.sampleRate * request.frameDurationMs / 1000)
        bytes_per_frame = frame_size * request.channels * 2
        encoder = opuslib_next.Encoder(request.sampleRate, request.channels, opuslib_next.APPLICATION_AUDIO)
        first_frame_time = [None]

        proc = await asyncio.create_subprocess_exec(
            "ffmpeg", "-hide_banner", "-loglevel", "error",
            "-i", "pipe:0", "-f", "s16le", "-ar", str(request.sampleRate),
            "-ac", str(request.channels), "pipe:1",
            stdin=asyncio.subprocess.PIPE,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.DEVNULL,
        )

        async def feed_mp3():
            try:
                async for chunk in communicate.stream():
                    if chunk["type"] == "audio":
                        proc.stdin.write(chunk["data"])
                        await proc.stdin.drain()
            except Exception as exc:
                logger.warning("tts_stream_feed_failed error=%s", exc)
            finally:
                try:
                    proc.stdin.close()
                except Exception:
                    pass

        feed_task = asyncio.create_task(feed_mp3())
        pcm_buffer = bytearray()

        try:
            while True:
                data = await proc.stdout.read(4096)
                if not data:
                    break
                pcm_buffer.extend(data)
                while len(pcm_buffer) >= bytes_per_frame:
                    chunk = bytes(pcm_buffer[:bytes_per_frame])
                    del pcm_buffer[:bytes_per_frame]
                    pcm = np.frombuffer(chunk, dtype=np.int16)
                    frame = encoder.encode(pcm.tobytes(), frame_size)
                    if first_frame_time[0] is None:
                        first_frame_time[0] = time.time()
                        logger.info("tts_stream_first_frame latencyMs=%d", int((time.time() - started) * 1000))
                    yield json.dumps({"frame": base64.b64encode(frame).decode("ascii")}) + "\n"
            if pcm_buffer:
                chunk = bytes(pcm_buffer) + b"\x00" * (bytes_per_frame - len(pcm_buffer))
                pcm = np.frombuffer(chunk, dtype=np.int16)
                frame = encoder.encode(pcm.tobytes(), frame_size)
                yield json.dumps({"frame": base64.b64encode(frame).decode("ascii")}) + "\n"
        finally:
            await proc.wait()
            try:
                await feed_task
            except Exception:
                pass
            logger.info("tts_stream_done totalMs=%d", int((time.time() - started) * 1000))
            yield json.dumps({"done": True, "latencyMs": int((time.time() - started) * 1000)}) + "\n"

    return StreamingResponse(generate(), media_type="application/x-ndjson")


@app.get("/internal/speech/files/{filename}")
def get_file(filename: str):
    if not filename.replace("_", "-").replace(".", "-").replace("-", "").isalnum() or ".." in filename:
        raise HTTPException(status_code=400, detail="invalid filename")
    path = OUTPUT_DIR / filename
    if not path.exists() or not path.is_file():
        raise HTTPException(status_code=404, detail="file not found")
    return FileResponse(path, media_type="audio/mpeg", filename=filename)


if __name__ == "__main__":
    import uvicorn
    uvicorn.run(app, host="0.0.0.0", port=int(os.getenv("SPEECH_WORKER_PORT", "8091")))
