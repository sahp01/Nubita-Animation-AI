import gc, os, uuid, threading, traceback
from pathlib import Path
from typing import Dict, Any

import torch
from PIL import Image, ImageOps
from fastapi import FastAPI, UploadFile, File, Form, HTTPException
from fastapi.responses import FileResponse
from diffusers import LTXConditionPipeline
from diffusers.pipelines.ltx.pipeline_ltx_condition import LTXVideoCondition
from diffusers.utils import export_to_video

ROOT = Path(os.getenv("NUBITA_DATA", "./nubita_data")); ROOT.mkdir(parents=True, exist_ok=True)
app = FastAPI(title="Nubita Animation AI API", version="0.1.0")
jobs: Dict[str, Dict[str, Any]] = {}
pipe = None
lock = threading.Lock()

@app.get("/health")
def health():
    return {"app": "Nubita Animation AI", "gpu": torch.cuda.is_available(), "model_loaded": pipe is not None}

def load_model():
    global pipe
    if pipe is None:
        if not torch.cuda.is_available():
            raise RuntimeError("No se detectó CUDA. Ejecuta el motor en un servidor con GPU NVIDIA.")
        dtype = torch.bfloat16 if torch.cuda.get_device_capability(0)[0] >= 8 else torch.float16
        pipe = LTXConditionPipeline.from_pretrained("Lightricks/LTX-Video-0.9.5", torch_dtype=dtype, low_cpu_mem_usage=True)
        pipe.enable_model_cpu_offload(); pipe.vae.enable_tiling()

def run_job(job_id, start_bytes, end_bytes, prompt, duration, fmt, quality, steps, seed):
    jobs[job_id]["status"] = "loading_model"
    try:
        with lock:
            load_model()
            from io import BytesIO
            with Image.open(BytesIO(start_bytes)) as im: start = ImageOps.exif_transpose(im).convert("RGB")
            with Image.open(BytesIO(end_bytes)) as im: end = ImageOps.exif_transpose(im).convert("RGB")
            dims = {
                "Ligera": {"Horizontal": (512,320), "Vertical": (320,512), "Cuadrado": (384,384)},
                "Media": {"Horizontal": (704,448), "Vertical": (448,704), "Cuadrado": (576,576)}
            }
            w,h = dims[quality][fmt]; frames_count = {2:33, 3:49, 5:81}[duration]; fps=16
            a=ImageOps.pad(start,(w,h),method=Image.Resampling.LANCZOS,color=(0,0,0))
            b=ImageOps.pad(end,(w,h),method=Image.Resampling.LANCZOS,color=(0,0,0))
            conditions=[LTXVideoCondition(image=a,frame_index=0,strength=1.0), LTXVideoCondition(image=b,frame_index=frames_count-1,strength=1.0)]
            full_prompt=("Hand-drawn 2D cel animated anime scene, clean line art, consistent character design and clothing, "
                "stable facial features, believable anatomy, coherent body movement, fixed camera, smooth natural motion, faithful colors, no scene cuts. " + prompt.strip())
            negative="deformed anatomy, extra fingers, extra limbs, inconsistent faces, changing clothing, melting, flicker, jitter, blurry, morphing, camera shake, text, watermark"
            jobs[job_id]["status"]="generating"
            with torch.inference_mode():
                result=pipe(conditions=conditions,prompt=full_prompt,negative_prompt=negative,width=w,height=h,
                    num_frames=frames_count,frame_rate=fps,num_inference_steps=steps,guidance_scale=3.0,
                    decode_timestep=0.05,decode_noise_scale=0.025,image_cond_noise_scale=0.025,
                    generator=torch.Generator(device="cpu").manual_seed(seed),output_type="pil")
            path=ROOT/f"{job_id}.mp4"; export_to_video(result.frames[0],str(path),fps=fps)
            jobs[job_id].update(status="completed",video=f"/jobs/{job_id}/video",width=w,height=h,fps=fps)
    except Exception as e:
        jobs[job_id].update(status="failed",error=str(e),trace=traceback.format_exc()[-5000:])
        gc.collect()
        if torch.cuda.is_available(): torch.cuda.empty_cache()

@app.post("/generate", status_code=202)
async def generate(start_image: UploadFile=File(...), end_image: UploadFile=File(...), prompt: str=Form(...), duration: int=Form(3), format: str=Form("Horizontal"), quality: str=Form("Ligera"), steps: int=Form(25), seed: int=Form(42)):
    if duration not in (2,3,5) or format not in ("Horizontal","Vertical","Cuadrado") or quality not in ("Ligera","Media") or not 20 <= steps <= 50:
        raise HTTPException(400,"Configuración no válida")
    start_bytes=await start_image.read(); end_bytes=await end_image.read()
    if len(start_bytes)>20_000_000 or len(end_bytes)>20_000_000: raise HTTPException(413,"Cada imagen debe pesar menos de 20 MB")
    job_id=uuid.uuid4().hex[:12]; jobs[job_id]={"status":"queued"}
    threading.Thread(target=run_job,args=(job_id,start_bytes,end_bytes,prompt,duration,format,quality,steps,seed),daemon=True).start()
    return {"job_id":job_id,"status":"queued","status_url":f"/jobs/{job_id}"}

@app.get("/jobs/{job_id}")
def job_status(job_id: str):
    if job_id not in jobs: raise HTTPException(404,"Trabajo no encontrado")
    return {"job_id":job_id,**jobs[job_id]}

@app.get("/jobs/{job_id}/video")
def job_video(job_id: str):
    path=ROOT/f"{job_id}.mp4"
    if job_id not in jobs or jobs[job_id].get("status")!="completed" or not path.exists(): raise HTTPException(404,"Video todavía no disponible")
    return FileResponse(path,media_type="video/mp4",filename=f"Nubita_{job_id}.mp4")
