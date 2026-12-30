FROM python:3.12-slim

WORKDIR /app

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    HF_HOME=/app/.cache/huggingface \
    ASSISTANT_EMBEDDING_MODEL=intfloat/multilingual-e5-small \
    ASSISTANT_EMBEDDING_LOCAL_ONLY=true

COPY requirements-runtime.txt .

# Package-index URL validation fixes apply to build tooling too.
RUN python -m pip install --no-cache-dir pip==26.2.2

RUN pip install --no-cache-dir \
    torch==2.13.0+cpu \
    --index-url https://download.pytorch.org/whl/cpu

# Build the pinned Pillow source with the same three codecs as the image API.
RUN apt-get update && apt-get install -y --no-install-recommends \
    build-essential libjpeg-dev libwebp-dev zlib1g-dev libjpeg62-turbo libwebp7 libwebpmux3 libwebpdemux2 zlib1g \
    && pip install --no-cache-dir -r requirements-runtime.txt \
    && apt-get purge -y --auto-remove build-essential libjpeg-dev libwebp-dev zlib1g-dev \
    && rm -rf /var/lib/apt/lists/* \
    && python -c "from PIL import features; assert all(features.check(f) for f in ('jpg', 'zlib', 'webp'))"

# Bake the pinned embedding model into the image. Production never depends on
# a Hugging Face download during startup or the first assistant request.
RUN ASSISTANT_EMBEDDING_LOCAL_ONLY=false python -c "from sentence_transformers import SentenceTransformer; SentenceTransformer('intfloat/multilingual-e5-small')"

COPY app ./app
COPY knowledge ./knowledge
COPY scripts ./scripts
COPY main.py .

RUN groupadd --system ekspersiz && \
    useradd --system --gid ekspersiz --home-dir /app --no-create-home ekspersiz && \
    chown -R ekspersiz:ekspersiz /app

USER ekspersiz

EXPOSE 8000

# Verify the real storage and embedding model before accepting traffic, in a
# separate Python process whose resident memory is reclaimed before Uvicorn starts.
CMD ["sh", "-c", "python -m scripts.check_startup_readiness && exec uvicorn main:app --host 0.0.0.0 --port 8000"]
