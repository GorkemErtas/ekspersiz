"""One-shot, read-only startup verification in a separate process.

The Docker entrypoint runs this before Uvicorn, so the temporary model
allocation is released by the OS when the check exits.
"""

import os
import time

from fastapi import HTTPException

import main as service
from app.assistant.embeddings import LocalMultilingualEmbedder


def check_startup_readiness() -> None:
    if len(os.getenv("AI_SERVICE_API_KEY", "").encode("utf-8")) < 32:
        raise RuntimeError("AI service authentication is not configured")
    service.deployment_readiness()

    # A sleeping database may need a short wake-up window. Retry only a
    # failed connection/check, not an explicitly invalid knowledge store.
    for attempt in range(3):
        try:
            readiness = service.assistant_readiness()
            break
        except HTTPException:
            if attempt == 2:
                raise RuntimeError("Assistant storage readiness check failed") from None
            time.sleep(2)
    if readiness["status"] != "READY":
        raise RuntimeError("Assistant knowledge store is not ready")

    # Use the actual configured model, offline. This is a local inference,
    # not a retrieval, a paid provider request, or a database mutation.
    vector = LocalMultilingualEmbedder().embed_query("Deployment readiness check")
    if len(vector) != LocalMultilingualEmbedder.DIMENSION:
        raise RuntimeError("Assistant embedding dimension is invalid")
    print("AI startup preflight passed: storage and local embeddings ready", flush=True)


if __name__ == "__main__":
    check_startup_readiness()
