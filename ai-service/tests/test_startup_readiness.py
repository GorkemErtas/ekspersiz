import os
import unittest
from unittest.mock import patch

from fastapi import HTTPException

from scripts import check_startup_readiness as startup


class StartupReadinessTest(unittest.TestCase):
    def setUp(self):
        mocks = [
            patch.dict(os.environ, {"AI_SERVICE_API_KEY": "test-key-" + "a" * 32}),
            patch.object(startup.service, "deployment_readiness", return_value={"status": "READY"}),
            patch.object(startup.service, "assistant_readiness", return_value={"status": "READY"}),
            patch.object(startup.LocalMultilingualEmbedder, "embed_query", return_value=[0.0] * 384),
            patch.object(startup.time, "sleep"),
        ]
        self.env, self.config, self.storage, self.encode, self.sleep = [mock.start() for mock in mocks]
        for mock in mocks:
            self.addCleanup(mock.stop)

    def test_valid_configuration_storage_and_model_checked_once(self):
        startup.check_startup_readiness()
        self.config.assert_called_once()
        self.storage.assert_called_once()
        self.encode.assert_called_once_with("Deployment readiness check")
        self.sleep.assert_not_called()

    def test_missing_key_fails_before_network_or_model_work(self):
        os.environ["AI_SERVICE_API_KEY"] = ""
        with self.assertRaisesRegex(RuntimeError, "authentication"):
            startup.check_startup_readiness()
        self.config.assert_not_called()
        self.storage.assert_not_called()
        self.encode.assert_not_called()

    def test_invalid_configuration_fails_before_network_or_model_work(self):
        self.config.side_effect = HTTPException(503, "Not ready")
        with self.assertRaises(HTTPException):
            startup.check_startup_readiness()
        self.storage.assert_not_called()
        self.encode.assert_not_called()

    def test_invalid_storage_does_not_load_model_or_retry(self):
        self.storage.return_value = {"status": "NOT_READY"}
        with self.assertRaisesRegex(RuntimeError, "knowledge store"):
            startup.check_startup_readiness()
        self.storage.assert_called_once()
        self.encode.assert_not_called()
        self.sleep.assert_not_called()

    def test_sleeping_database_has_bounded_retry(self):
        self.storage.side_effect = [HTTPException(503), HTTPException(503), {"status": "READY"}]
        startup.check_startup_readiness()
        self.assertEqual(3, self.storage.call_count)
        self.assertEqual(2, self.sleep.call_count)
        self.encode.assert_called_once()

    def test_unavailable_database_stops_startup(self):
        self.storage.side_effect = HTTPException(503)
        with self.assertRaisesRegex(RuntimeError, "storage readiness"):
            startup.check_startup_readiness()
        self.assertEqual(3, self.storage.call_count)
        self.assertEqual(2, self.sleep.call_count)
        self.encode.assert_not_called()

    def test_incompatible_or_unavailable_model_stops_startup(self):
        self.encode.return_value = [0.0] * 12
        with self.assertRaisesRegex(RuntimeError, "dimension"):
            startup.check_startup_readiness()
        self.encode.side_effect = RuntimeError("Local model unavailable")
        with self.assertRaisesRegex(RuntimeError, "Local model unavailable"):
            startup.check_startup_readiness()
