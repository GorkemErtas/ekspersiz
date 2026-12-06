import unittest
from unittest.mock import patch

import main
from app.assistant.api_schemas import AssistantPlanRequest
from app.assistant.domain_classifier import DomainAssessment
from app.assistant.routing import AssistantIntent as Intent
from app.assistant.schemas import RetrievedChunk


class AssistantRoutingTest(unittest.TestCase):
    def setUp(self):
        self.assess = self.enterContext(patch.object(main.assistant_router, "assess"))
        self.retriever = self.enterContext(patch.object(main, "get_assistant_retriever"))
        self.retriever.return_value.settings.evidence_min_similarity = 0.62

    def plan(self, question, intent, source, tool=None, query=None, clarify=False, relevance=0.95, **request):
        self.assess.return_value = DomainAssessment(
            relevance, 0.9, intent, source == "APP_KNOWLEDGE", source, tool, "fixture",
            standalone_query=query, clarification_needed=clarify)
        return main.plan_assistant_turn(AssistantPlanRequest(question=question, **request))

    def test_follow_up_uses_only_resolved_application_query_and_attributes_the_source(self):
        self.retriever.return_value.retrieve.return_value = [
            RetrievedChunk(1, "help", "Krediler", "APP_HELP", "Uygulama", 0.83, source_name="EksperSiz")]
        query = "EksperSiz analiz kredileri nasıl çalışır?"
        result = self.plan("Peki krediler?", Intent.APP_HELP, "APP_KNOWLEDGE", query=query,
                           history=[{"role": "user", "content": "EksperSiz hasar analizi nasıl yapılır?"}])
        self.assess.assert_called_once()
        self.assertIn("hasar analizi", self.assess.call_args.kwargs["conversation_context"])
        self.retriever.return_value.retrieve.assert_called_once_with(query)
        self.assertTrue(result.evidence_sufficient)
        self.assertEqual("EksperSiz", result.context[0].source_name)
        self.assertIsNone(result.public_query)

    def test_general_questions_use_web_and_personal_questions_use_only_authorized_tools(self):
        for question in ("Motor neden hararet yapar?", "Otomatik ve manuel vites farkı nedir?"):
            plan = self.plan(question, Intent.VEHICLE_GENERAL, "PUBLIC_WEB", query=question)
            self.assertEqual(question, plan.public_query)
            self.assertFalse(plan.use_rag)
            self.assertIsNone(plan.tool_name)
        for question, intent, tool in (
            ("Araçlarım neler?", Intent.USER_VEHICLE, "getMyVehicles"),
            ("Sıradaki bakımım?", Intent.REMINDER, "getUpcomingReminders"),
            ("Son hasar analizim?", Intent.DAMAGE_HISTORY, "getDamageHistory"),
        ):
            plan = self.plan(question, intent, "USER_DATA", tool)
            self.assertEqual(tool, plan.tool_name)
            self.assertIsNone(plan.public_query)
        self.retriever.assert_not_called()

    def test_ambiguity_mixed_domain_and_rejection_do_not_fetch_evidence(self):
        self.assertTrue(self.plan("Hangisi?", Intent.APP_HELP, "APP_KNOWLEDGE", clarify=True).clarification_needed)
        mixed = self.plan("Araçlarımı listele ve harareti açıkla", Intent.USER_VEHICLE,
                          "USER_DATA", "getMyVehicles", clarify=True)
        self.assertTrue(mixed.clarification_needed)
        self.assertFalse(self.plan("Şiir", Intent.OUT_OF_SCOPE, "NONE").in_scope)
        self.assertFalse(self.plan("?", Intent.APP_HELP, "APP_KNOWLEDGE", relevance=0.2).in_scope)
        self.retriever.assert_not_called()

    def test_missing_vehicle_identity_clarifies_without_spec_retrieval(self):
        result = self.plan("Kaç hava yastığı?", Intent.VEHICLE_SPEC, "PUBLIC_WEB", query="Hava yastığı")
        self.assertTrue(result.clarification_needed)
        self.assertIn("marka", result.clarification_message)
        self.retriever.assert_not_called()

    def test_failed_or_inconsistent_classification_never_falls_back(self):
        for intent, source, tool in ((Intent.APP_HELP, "PUBLIC_WEB", None),
                                     (Intent.VEHICLE_SPEC, "APP_KNOWLEDGE", None),
                                     (Intent.DAMAGE_HISTORY, "PUBLIC_WEB", None),
                                     (Intent.REMINDER, "USER_DATA", "getMyVehicles"),
                                     (Intent.MAINTENANCE, "PUBLIC_WEB", None)):
            with self.assertRaises(RuntimeError):
                self.plan("?", intent, source, tool)
        self.assess.side_effect = RuntimeError("timeout")
        with self.assertRaises(RuntimeError):
            self.plan("?", Intent.APP_HELP, "APP_KNOWLEDGE")
        self.retriever.assert_not_called()
