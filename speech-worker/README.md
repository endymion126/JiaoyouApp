# Speech Worker

Python 3.12 service for ASR/TTS.

- ASR: `faster-whisper`
- TTS: `edge-tts`
- Audio conversion prerequisite: `ffmpeg`

## Run

```bash
cd speech-worker
python -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
uvicorn main:app --host 0.0.0.0 --port 8091
```

Health check: `GET http://localhost:8091/internal/speech/health`
