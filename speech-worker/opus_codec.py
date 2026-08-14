import base64
import wave
from io import BytesIO
from pathlib import Path
from typing import Iterable, List, Tuple

import numpy as np
import opuslib_next
from pydub import AudioSegment


DEFAULT_SAMPLE_RATE = 16000
DEFAULT_CHANNELS = 1
DEFAULT_FRAME_DURATION_MS = 60


def decode_opus_frames_to_wav_with_energy(
    frames: Iterable[bytes],
    sample_rate: int = DEFAULT_SAMPLE_RATE,
    channels: int = DEFAULT_CHANNELS,
    frame_duration_ms: int = DEFAULT_FRAME_DURATION_MS,
):
    decoder = opuslib_next.Decoder(sample_rate, channels)
    frame_size = int(sample_rate * frame_duration_ms / 1000)
    pcm_parts = []
    max_rms = 0.0
    total_frames = 0
    for frame in frames:
        if frame:
            pcm = decoder.decode(frame, frame_size)
            pcm_parts.append(pcm)
            total_frames += 1
            arr = np.frombuffer(pcm, dtype=np.int16).astype(np.float32)
            if arr.size:
                rms = float(np.sqrt(np.mean(arr * arr)))
                if rms > max_rms:
                    max_rms = rms
    pcm_bytes = b"".join(pcm_parts)
    wav_buffer = BytesIO()
    with wave.open(wav_buffer, "wb") as wav_file:
        wav_file.setnchannels(channels)
        wav_file.setsampwidth(2)
        wav_file.setframerate(sample_rate)
        wav_file.writeframes(pcm_bytes)
    return wav_buffer.getvalue(), max_rms, total_frames


def decode_opus_frames_to_wav_bytes(
    frames: Iterable[bytes],
    sample_rate: int = DEFAULT_SAMPLE_RATE,
    channels: int = DEFAULT_CHANNELS,
    frame_duration_ms: int = DEFAULT_FRAME_DURATION_MS,
) -> bytes:
    wav_bytes, _max_rms, _total_frames = decode_opus_frames_to_wav_with_energy(
        frames, sample_rate, channels, frame_duration_ms
    )
    return wav_bytes


def encode_pcm_to_opus_frames(
    pcm_bytes: bytes,
    sample_rate: int = DEFAULT_SAMPLE_RATE,
    channels: int = DEFAULT_CHANNELS,
    frame_duration_ms: int = DEFAULT_FRAME_DURATION_MS,
) -> List[bytes]:
    encoder = opuslib_next.Encoder(sample_rate, channels, opuslib_next.APPLICATION_AUDIO)
    frame_size = int(sample_rate * frame_duration_ms / 1000)
    bytes_per_frame = frame_size * channels * 2
    frames = []
    for offset in range(0, len(pcm_bytes), bytes_per_frame):
        chunk = pcm_bytes[offset : offset + bytes_per_frame]
        if len(chunk) < bytes_per_frame:
            chunk += b"\x00" * (bytes_per_frame - len(chunk))
        pcm_frame = np.frombuffer(chunk, dtype=np.int16)
        frames.append(encoder.encode(pcm_frame.tobytes(), frame_size))
    return frames


def audio_file_to_opus_frames(
    path: Path,
    sample_rate: int = DEFAULT_SAMPLE_RATE,
    channels: int = DEFAULT_CHANNELS,
    frame_duration_ms: int = DEFAULT_FRAME_DURATION_MS,
) -> Tuple[List[bytes], float]:
    # 不强制指定格式，让pydub自动检测
    audio = AudioSegment.from_file(str(path))
    audio = audio.set_channels(channels).set_frame_rate(sample_rate).set_sample_width(2)
    duration_seconds = len(audio) / 1000.0
    return encode_pcm_to_opus_frames(audio.raw_data, sample_rate, channels, frame_duration_ms), duration_seconds


def frames_to_base64(frames: Iterable[bytes]) -> List[str]:
    return [base64.b64encode(frame).decode("ascii") for frame in frames]


def base64_to_frames(frames: Iterable[str]) -> List[bytes]:
    return [base64.b64decode(frame) for frame in frames if frame]
