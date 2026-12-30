import os
import json
import unittest
from unittest.mock import patch

from fastapi import FastAPI, Request
import main
from app.service_security import ServiceSecurityMiddleware

KEY = b"test-service-key-at-least-32-characters"


async def request(app, path="/api/v1/assistant/plan", headers=(), chunks=(b"{}",), method="POST"):
    sent = []
    reads = 0
    async def receive():
        nonlocal reads
        body = chunks[reads]
        reads += 1
        return {"type": "http.request", "body": body, "more_body": reads < len(chunks)}
    async def send(message):
        sent.append(message)
    await app({"type": "http", "asgi": {"version": "3.0"}, "http_version": "1.1",
               "method": method, "scheme": "http", "path": path, "root_path": "",
               "query_string": b"", "headers": list(headers), "server": ("test", 80),
               "client": ("127.0.0.1", 1234)}, receive, send)
    return next(m["status"] for m in sent if m["type"] == "http.response.start"), reads


class ServiceSecurityTest(unittest.IsolatedAsyncioTestCase):
    def app(self, secret=KEY.decode()):
        app = FastAPI()
        self.operations = 0
        @app.post("/api/v1/assistant/plan")
        async def plan(req: Request):
            await req.body()
            self.operations += 1
            return {"ok": True}
        @app.get("/health")
        async def health():
            return {"status": "UP"}
        with patch.dict(os.environ, {"AI_SERVICE_API_KEY": secret}):
            return ServiceSecurityMiddleware(app)

    async def test_missing_or_wrong_credentials_rejected_before_reading_body(self):
        for headers in ((), ((b"x-ai-service-key", b"wrong"),),
                        ((b"x-ai-service-key", KEY), (b"x-ai-service-key", KEY))):
            app = self.app()
            status, reads = await request(app, headers=headers)
            self.assertEqual((401, 0), (status, reads))
            self.assertEqual(0, self.operations)

    async def test_missing_configuration_fails_closed_but_health_works(self):
        app = self.app("")
        self.assertEqual(503, (await request(app))[0])
        self.assertEqual(200, (await request(app, "/health", method="GET"))[0])
        self.assertEqual(503, (await request(app, "/health", method="POST"))[0])

    async def test_authenticated_backend_request_runs_once(self):
        status, _ = await request(self.app(), headers=((b"x-ai-service-key", KEY),))
        self.assertEqual(200, status)
        self.assertEqual(1, self.operations)

    async def test_content_length_limit_rejects_before_body(self):
        status, reads = await request(self.app(), headers=(
            (b"x-ai-service-key", KEY), (b"content-length", b"262145")))
        self.assertEqual((413, 0), (status, reads))

    async def test_chunked_body_cannot_bypass_limit(self):
        status, _ = await request(self.app(), headers=((b"x-ai-service-key", KEY),),
                                  chunks=(b"x" * 140000, b"x" * 140000))
        self.assertEqual(413, status)
        self.assertEqual(0, self.operations)

    async def test_existing_unicode_history_budget_remains_supported(self):
        payload = json.dumps({"question": "ç" * 2000, "history": [
            {"role": "user", "content": "ç" * 2000} for _ in range(6)
        ]}, ensure_ascii=True).encode()
        status, _ = await request(self.app(), headers=((b"x-ai-service-key", KEY),),
                                  chunks=(payload,))
        self.assertEqual(200, status)
        self.assertEqual(1, self.operations)


class DeploymentReadinessTest(unittest.IsolatedAsyncioTestCase):
    async def test_readiness_checks_configuration_without_database_or_model(self):
        with patch.dict(os.environ, {"AI_SERVICE_API_KEY": KEY.decode(),
                                     "ASSISTANT_EMBEDDING_LOCAL_ONLY": "true",
                                     "DATABASE_URL": "postgresql://test/railway",
                                     "DAMAGE_ANALYSIS_ENABLED": "true"}), \
                patch.object(main.vision_runtime, "status", return_value="READY") as vision, \
                patch.object(main, "PgVectorKnowledgeStore") as storage, \
                patch.object(main, "get_assistant_retriever") as retriever:
            storage.return_value.readiness.return_value = {
                "pgvector": True, "active_documents": 3, "active_chunks": 19,
                "embedding_dimensions": 384,
            }
            app = main.app.build_middleware_stack()
            for _ in range(20):
                self.assertEqual(200, (await request(app, "/ready", method="GET"))[0])
            retriever.assert_not_called()
            storage.assert_not_called()
            self.assertEqual(401, (await request(app, "/api/v1/assistant/readiness", method="GET"))[0])
            storage.assert_not_called()
            self.assertEqual(200, (await request(app, "/api/v1/assistant/readiness", method="GET",
                                                 headers=((b"x-ai-service-key", KEY),)))[0])
            storage.assert_called_once()
            storage.return_value.readiness.assert_called_once()
            vision.return_value = "UNAVAILABLE"
            storage.reset_mock()
            self.assertEqual(503, (await request(app, "/ready", method="GET"))[0])
            vision.return_value = "READY"
            os.environ["DATABASE_URL"] = ""
            self.assertEqual(503, (await request(app, "/ready", method="GET"))[0])
            os.environ["DATABASE_URL"] = "postgresql://test/railway"
            with patch.dict(os.environ, {"ASSISTANT_RETRIEVAL_FINAL_K": "999"}):
                self.assertEqual(503, (await request(app, "/ready", method="GET"))[0])
            os.environ["ASSISTANT_EMBEDDING_LOCAL_ONLY"] = "false"
            self.assertEqual(503, (await request(app, "/ready", method="GET"))[0])
            storage.assert_not_called()
            retriever.assert_not_called()

    async def test_missing_key_blocks_readiness_but_not_liveness(self):
        with patch.dict(os.environ, {"AI_SERVICE_API_KEY": ""}):
            app = main.app.build_middleware_stack()
            self.assertEqual(503, (await request(app, "/ready", method="GET"))[0])
            self.assertEqual(200, (await request(app, "/health", method="GET"))[0])
