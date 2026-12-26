# Nubita Animation AI — Android prototype 0.1

This is the first installable-app project for the Nubita animation workflow. The Android app is a controller/client; the LTX-Video model runs on a separate NVIDIA GPU server. A phone alone is not expected to run this 2B video model.

## What is implemented
- Android UI for selecting the start/end images.
- Motion prompt, duration (2/3/5 seconds), aspect ratio, quality, inference steps and seed.
- Multipart upload to the generation API.
- Job polling and automatic MP4 download to `Movies` when finished.
- FastAPI backend using the same LTX-Video 0.9.5 conditioning approach from the recovered notebook.
- GitHub Actions workflow to compile a debug APK and publish it as a workflow artifact.

## Important current limits
- This source project has not yet been compiled on a real Android build runner in this session.
- The model inference path is integrated but has not been validated on a live GPU. It needs a CUDA-capable NVIDIA GPU and substantial VRAM/system memory; model download is several GB.
- No cloud GPU endpoint is provisioned. Do not expose the API publicly without authentication, HTTPS, upload limits and rate limiting. For first test, run the backend on a trusted private network and set the app's server URL to that machine's LAN address.
- Output anatomy and exact character consistency are not guaranteed by the base model.

## Build the APK with GitHub Actions
1. Create a GitHub repository and upload the contents of this folder.
2. Open **Actions** → **Build Nubita Android APK** → **Run workflow**.
3. When it finishes, open the run and download the artifact `Nubita-Animation-AI-debug-apk`.
4. Extract `app-debug.apk` and install it on Android. Android may ask permission to install from that source.

The workflow builds a debug APK for testing, not a Play Store release.

## Start the GPU backend
On a Linux machine with NVIDIA drivers and Docker GPU support:

```bash
docker build -t nubita-ai ./backend
docker run --gpus all -p 8000:8000 -v nubita-data:/data nubita-ai
```

Check `http://SERVER_IP:8000/health`. The first generation downloads model weights. In the app, enter `http://SERVER_IP:8000` as the server URL. For local testing, both devices must be on the same trusted Wi-Fi network.

For non-Docker setup, install `backend/requirements.txt` in a compatible CUDA PyTorch environment, then run:

```bash
cd backend
uvicorn main:app --host 0.0.0.0 --port 8000
```

## API
- `GET /health`
- `POST /generate` multipart fields: `start_image`, `end_image`, `prompt`, `duration`, `format`, `quality`, `steps`, `seed`
- `GET /jobs/{job_id}`
- `GET /jobs/{job_id}/video`

## Project layout
- `android/`: Kotlin + Jetpack Compose app.
- `backend/`: FastAPI + Diffusers inference service.
- `.github/workflows/android-apk.yml`: hosted Android build.
