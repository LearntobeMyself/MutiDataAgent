import logging
import os
from contextlib import asynccontextmanager

from fastapi import FastAPI, File, HTTPException, Request, UploadFile
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field

from app.api_token import allows_anonymous
from app.bge_embedder import DIMENSION, embed_texts, embedding_state, load_model
from app.pdf_parse import ResourceLimitError, parse_document as parse_uploaded_file, validate_resource_limits

log = logging.getLogger("uvicorn.error")


@asynccontextmanager
async def lifespan(_app: FastAPI):
    try:
        load_model()
    except RuntimeError as exc:
        log.error("%s", exc)
    yield


app = FastAPI(title="MutiDataAgent AI Service", version="0.1.0", lifespan=lifespan)


@app.middleware("http")
async def require_api_token(request: Request, call_next):
    token = os.environ.get("API_TOKEN", "").strip()
    raw = request.scope.get("raw_path") or b""
    raw_path = raw.decode("utf-8", "replace") if isinstance(raw, (bytes, bytearray)) else str(raw)
    if allows_anonymous(request.method, request.url.path, raw_path, token):
        return await call_next(request)
    if request.headers.get("authorization") == f"Bearer {token}":
        return await call_next(request)
    return JSONResponse(status_code=401, content={"detail": "需要访问令牌"})


class EmbedRequest(BaseModel):
    texts: list[str] = Field(default_factory=list)


@app.get("/health")
def health():
    embedding, detail = embedding_state()
    return {
        "status": "UP" if embedding == "UP" else "DEGRADED",
        "service": "ai-service",
        "embedding": embedding,
        "embeddingDetail": detail,
    }


@app.post("/documents/parse")
async def parse_document(file: UploadFile = File(...)):
    data = await file.read()
    try:
        validate_resource_limits(data, file.filename or "")
        pages = parse_uploaded_file(data, file.filename or "")
    except ResourceLimitError as exc:
        raise HTTPException(status_code=exc.status_code, detail=f"{exc.code}: {exc.message}") from exc
    except Exception as exc:
        raise HTTPException(status_code=400, detail=f"parse failed: {exc}") from exc
    return {
        "documentName": file.filename or "document.pdf",
        "pageCount": len(pages),
        "pages": pages,
    }


@app.post("/api/embedding")
@app.post("/embeddings")
def embeddings(body: EmbedRequest):
    if len(body.texts) > 8:
        raise HTTPException(status_code=400, detail="at most 8 texts per embedding request")
    try:
        vectors = embed_texts(body.texts)
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"embedding failed: {exc}") from exc
    return {"dimension": DIMENSION, "embeddings": vectors}
