import gc
import os
import uuid
import threading
import traceback
from pathlib import Path
from typing import Dict, Any, Optional
from io import BytesIO

import torch
from PIL import Image, ImageOps
from fastapi import FastAPI, UploadFile, File, Form, HTTPException
from fastapi.responses import FileResponse
from diffusers import LTXConditionPipeline
from diffusers.pipelines.ltx.pipeline_ltx_condition import LTXVideoCondition
from diffusers.utils import export_to_video

ROOT = Path(os.getenv("NUBITA_DATA", "./nubita_data"))
ROOT.mkdir(parents=True, exist_ok=True)

app = FastAPI(title="Nubita Animation AI API", version="0.2.0")
jobs: Dict[str, Dict[str, Any]] = {}
pipe = None
lock = threading.Lock()

MAX_IMAGE_SIZE = 20_000_000


@app.get("/health")
def health():
    return {
        "app": "Nubita Animation AI",
        "gpu": torch.cuda.is_available(),
        "model_loaded": pipe is not None
    }


def load_model():
    global pipe

    if pipe is None:
        if not torch.cuda.is_available():
            raise RuntimeError(
                "No se detectó CUDA. Se necesita un servidor con GPU NVIDIA."
            )

        dtype = (
            torch.bfloat16
            if torch.cuda.get_device_capability(0)[0] >= 8
            else torch.float16
        )

        pipe = LTXConditionPipeline.from_pretrained(
            "Lightricks/LTX-Video-0.9.5",
            torch_dtype=dtype,
            low_cpu_mem_usage=True
        )

        pipe.enable_model_cpu_offload()
        pipe.vae.enable_tiling()


def decode_image(image_bytes):
    if not image_bytes:
        raise ValueError("La imagen recibida está vacía.")

    with Image.open(BytesIO(image_bytes)) as im:
        return ImageOps.exif_transpose(im).convert("RGB")


def run_job(
    job_id,
    mode,
    start_bytes,
    end_bytes,
    prompt,
    duration,
    fmt,
    quality,
    steps,
    seed,
    style
):
    jobs[job_id]["status"] = "loading_model"

    try:
        with lock:
            load_model()

            dims = {
                "Ligera": {
                    "Horizontal": (512, 320),
                    "Vertical": (320, 512),
                    "Cuadrado": (384, 384)
                },
                "Media": {
                    "Horizontal": (704, 448),
                    "Vertical": (448, 704),
                    "Cuadrado": (576, 576)
                }
            }

            w, h = dims[quality][fmt]
            frames_count = {2: 33, 3: 49, 5: 81}[duration]
            fps = 16

            conditions = None

            if mode in ("image", "two_images"):
                start = decode_image(start_bytes)
                a = ImageOps.pad(
                    start,
                    (w, h),
                    method=Image.Resampling.LANCZOS,
                    color=(0, 0, 0)
                )

                conditions = [
                    LTXVideoCondition(
                        image=a,
                        frame_index=0,
                        strength=1.0
                    )
                ]

            if mode == "two_images":
                end = decode_image(end_bytes)
                b = ImageOps.pad(
                    end,
                    (w, h),
                    method=Image.Resampling.LANCZOS,
                    color=(0, 0, 0)
                )

                conditions.append(
                    LTXVideoCondition(
                        image=b,
                        frame_index=frames_count - 1,
                        strength=1.0
                    )
                )

            if style == "2D":
                style_prompt = (
                    "2D animated scene, hand-drawn animation, "
                    "clean line art, coherent character design, "
                    "consistent clothing, natural movement, "
                    "believable anatomy, faithful colors. "
                )
            else:
                style_prompt = (
                    "High quality 3D animated scene, detailed "
                    "three-dimensional characters, realistic "
                    "3D anatomy, consistent character design, "
                    "natural body movement, detailed lighting "
                    "and textures. "
                )

            full_prompt = (
                style_prompt
                + "Stable facial features, coherent movement, "
                "smooth animation, fixed camera unless requested, "
                "no unwanted scene cuts. "
                + prompt.strip()
            )

            negative = (
                "deformed anatomy, extra fingers, extra limbs, "
                "inconsistent faces, changing clothing, melting, "
                "flicker, jitter, blurry, morphing, camera shake, "
                "text, watermark"
            )

            jobs[job_id]["status"] = "generating"

            generation_args = {
                "prompt": full_prompt,
                "negative_prompt": negative,
                "width": w,
                "height": h,
                "num_frames": frames_count,
                "frame_rate": fps,
                "num_inference_steps": steps,
                "guidance_scale": 3.0,
                "decode_timestep": 0.05,
                "decode_noise_scale": 0.025,
                "image_cond_noise_scale": 0.025,
                "generator": torch.Generator(
                    device="cpu"
                ).manual_seed(seed),
                "output_type": "pil"
            }

            if conditions is not None:
                generation_args["conditions"] = conditions

            with torch.inference_mode():
                result = pipe(**generation_args)

            path = ROOT / f"{job_id}.mp4"

            export_to_video(
                result.frames[0],
                str(path),
                fps=fps
            )

            jobs[job_id].update(
                status="completed",
                video=f"/jobs/{job_id}/video",
                width=w,
                height=h,
                fps=fps,
                mode=mode,
                style=style
            )

    except Exception as e:
        jobs[job_id].update(
            status="failed",
            error=str(e),
            trace=traceback.format_exc()[-5000:]
        )

    finally:
        gc.collect()

        if torch.cuda.is_available():
            torch.cuda.empty_cache()


@app.post("/generate", status_code=202)
async def generate(
    start_image: Optional[UploadFile] = File(None),
    end_image: Optional[UploadFile] = File(None),
    prompt: str = Form(...),
    mode: str = Form("two_images"),
    duration: int = Form(3),
    format: str = Form("Horizontal"),
    quality: str = Form("Ligera"),
    steps: int = Form(25),
    seed: int = Form(42),
    style: str = Form("3D")
):
    if mode not in ("text", "image", "two_images"):
        raise HTTPException(400, "Modalidad no válida.")

    if not prompt.strip():
        raise HTTPException(400, "Debes escribir una descripción.")

    if mode == "image" and start_image is None:
        raise HTTPException(400, "Esta modalidad necesita una imagen inicial.")

    if mode == "two_images" and (
        start_image is None or end_image is None
    ):
        raise HTTPException(400, "Necesitas las dos imágenes.")

    if mode == "text" and (
        start_image is not None or end_image is not None
    ):
        raise HTTPException(400, "La modalidad desde cero no utiliza imágenes.")

    if duration not in (2, 3, 5):
        raise HTTPException(400, "Duración no válida.")

    if format not in ("Horizontal", "Vertical", "Cuadrado"):
        raise HTTPException(400, "Formato no válido.")

    if quality not in ("Ligera", "Media"):
        raise HTTPException(400, "Calidad no válida.")

    if not 20 <= steps <= 50:
        raise HTTPException(400, "Los pasos deben estar entre 20 y 50.")

    if style not in ("2D", "3D"):
        raise HTTPException(400, "Estilo no válido.")

    start_bytes = None
    end_bytes = None

    if start_image is not None:
        start_bytes = await start_image.read()

        if len(start_bytes) > MAX_IMAGE_SIZE:
            raise HTTPException(413, "La imagen inicial supera los 20 MB.")

        if not start_bytes:
            raise HTTPException(400, "La imagen inicial está vacía.")

    if end_image is not None:
        end_bytes = await end_image.read()

        if len(end_bytes) > MAX_IMAGE_SIZE:
            raise HTTPException(413, "La imagen final supera los 20 MB.")

        if not end_bytes:
            raise HTTPException(400, "La imagen final está vacía.")

    job_id = uuid.uuid4().hex[:12]
    jobs[job_id] = {"status": "queued", "mode": mode}

    thread = threading.Thread(
        target=run_job,
        args=(
            job_id,
            mode,
            start_bytes,
            end_bytes,
            prompt,
            duration,
            format,
            quality,
            steps,
            seed,
            style
        ),
        daemon=True
    )

    thread.start()

    return {
        "job_id": job_id,
        "status": "queued",
        "mode": mode,
        "status_url": f"/jobs/{job_id}"
    }


@app.get("/jobs/{job_id}")
def job_status(job_id: str):
    if job_id not in jobs:
        raise HTTPException(404, "Trabajo no encontrado.")

    return {
        "job_id": job_id,
        **jobs[job_id]
    }


@app.get("/jobs/{job_id}/video")
def job_video(job_id: str):
    path = ROOT / f"{job_id}.mp4"

    if (
        job_id not in jobs
        or jobs[job_id].get("status") != "completed"
        or not path.exists()
    ):
        raise HTTPException(404, "Video todavía no disponible.")

    return FileResponse(
        path,
        media_type="video/mp4",
        filename=f"Nubita_{job_id}.mp4"
    )
