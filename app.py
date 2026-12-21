import json
import os
import queue
import threading
import uuid
from typing import Dict, List, Optional

from fastapi import FastAPI, HTTPException
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, JSONResponse, StreamingResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field

from checker_engine import HAS_CURL_CFFI, TikTokCommentCheckerEngine

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
STATIC_DIR = os.path.join(BASE_DIR, "static")

app = FastAPI(title="TikTok Comment Checker ULTRA Web")

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=False,
    allow_methods=["*"],
    allow_headers=["*"],
)

# Active stop events keyed by job_id
_jobs_lock = threading.Lock()
_active_jobs: Dict[str, threading.Event] = {}


class LinkItem(BaseModel):
    idx: int
    url: str


class CheckRequest(BaseModel):
    job_id: Optional[str] = None
    links_text: Optional[str] = ""
    items: Optional[List[LinkItem]] = None
    max_hours: float = Field(default=24.0, gt=0, le=8760)
    scan_depth: int = Field(default=100, ge=10, le=300)
    batch_size: int = Field(default=10, ge=1, le=25)
    workers: int = Field(default=2, ge=1, le=4)
    only_target_user: bool = True
    auto_retry: bool = True
    kw_nick: str = ""
    kw_cmt: str = ""
    raw_cookie: str = ""
    proxy: str = ""


class StopRequest(BaseModel):
    job_id: str


@app.get("/health")
def health():
    return {
        "status": "ok",
        "http_client": "curl_cffi" if HAS_CURL_CFFI else "requests",
    }


@app.get("/manifest.json")
def manifest():
    return JSONResponse(
        {
            "name": "TikTok CMT Checker",
            "short_name": "TT Checker",
            "start_url": "/",
            "display": "standalone",
            "background_color": "#0d1117",
            "theme_color": "#0d1117",
            "orientation": "portrait",
            "icons": [],
        }
    )


@app.post("/api/stop")
def stop_job(req: StopRequest):
    with _jobs_lock:
        ev = _active_jobs.get(req.job_id)
    if ev is None:
        return {"ok": False, "message": "Không tìm thấy phiên đang chạy."}
    ev.set()
    return {"ok": True, "message": "Đã gửi lệnh dừng."}


@app.post("/api/check")
def check_comments(req: CheckRequest):
    if req.items:
        indexed_links = [(item.idx, item.url.strip()) for item in req.items if item.url.strip()]
    else:
        parsed_urls = TikTokCommentCheckerEngine.extract_links_from_text(req.links_text or "")
        indexed_links = list(enumerate(parsed_urls))

    if not indexed_links:
        raise HTTPException(status_code=400, detail="Vui lòng nhập ít nhất 1 link comment TikTok.")

    job_id = (req.job_id or "").strip() or uuid.uuid4().hex
    ev_queue: queue.Queue = queue.Queue()
    stop_event = threading.Event()

    with _jobs_lock:
        _active_jobs[job_id] = stop_event

    params = {
        "max_hours": req.max_hours,
        "scan_depth": req.scan_depth,
        "batch_size": req.batch_size,
        "workers": req.workers,
        "only_target_user": req.only_target_user,
        "auto_retry": req.auto_retry,
        "kw_nick": req.kw_nick.strip(),
        "kw_cmt": req.kw_cmt.strip(),
        "raw_cookie": req.raw_cookie.strip(),
        "proxy": req.proxy.strip(),
    }

    engine = TikTokCommentCheckerEngine(ev_queue, stop_event, params)
    worker = threading.Thread(target=engine.run, args=(indexed_links,), daemon=True)
    worker.start()

    def sse_stream():
        try:
            init_payload = json.dumps(
                {
                    "job_id": job_id,
                    "total": len(indexed_links),
                    "links": [{"idx": i, "url": u} for i, u in indexed_links],
                },
                ensure_ascii=False,
            )
            yield f"event: init\ndata: {init_payload}\n\n"

            while True:
                try:
                    ev_type, data = ev_queue.get(timeout=15)
                except queue.Empty:
                    # Keep-alive heartbeat for mobile/proxy connections
                    yield ": ping\n\n"
                    continue

                payload = json.dumps(data, ensure_ascii=False)
                yield f"event: {ev_type}\ndata: {payload}\n\n"

                if ev_type == "done":
                    break
        except GeneratorExit:
            stop_event.set()
        finally:
            stop_event.set()
            with _jobs_lock:
                _active_jobs.pop(job_id, None)

    return StreamingResponse(
        sse_stream(),
        media_type="text/event-stream",
        headers={
            "Cache-Control": "no-cache",
            "Connection": "keep-alive",
            "X-Accel-Buffering": "no",
        },
    )


if os.path.isdir(STATIC_DIR):
    app.mount("/static", StaticFiles(directory=STATIC_DIR), name="static")


@app.get("/")
def serve_index():
    for candidate in (
        os.path.join(STATIC_DIR, "index.html"),
        os.path.join(BASE_DIR, "index.html"),
    ):
        if os.path.isfile(candidate):
            return FileResponse(
                candidate,
                headers={
                    "Cache-Control": "no-store, no-cache, must-revalidate, max-age=0",
                    "Pragma": "no-cache",
                    "Expires": "0",
                },
            )
    return JSONResponse({"message": "index.html not found (checked static/index.html and index.html)"}, status_code=404)


if __name__ == "__main__":
    import uvicorn
    port = int(os.environ.get("PORT", "8000"))
    uvicorn.run("app:app", host="0.0.0.0", port=port)
