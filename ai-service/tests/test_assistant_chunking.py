import unittest

from unittest.mock import Mock
from app.assistant.chunking import HybridSemanticChunker
from app.assistant.schemas import KnowledgeDocument


class HybridSemanticChunkerTest(unittest.TestCase):
    def test_preserves_heading_and_all_oversized_section_tokens(self):
        body = " ".join(f"kelime{i}" for i in range(260))
        document = KnowledgeDocument(
            slug="muayene", title="Muayene", category="INSPECTION",
            content=f"# Muayene Öncesi\n{body}",
        )
        chunks = HybridSemanticChunker(Mock(embed_passages=Mock(return_value=[[1.0]] * 3)),
                                       target_tokens=120, max_tokens=120).chunk(document)
        self.assertEqual(3, len(chunks))
        self.assertTrue(all(chunk.heading == "Muayene Öncesi" for chunk in chunks))
        self.assertEqual(body.split(), [token for chunk in chunks for token in chunk.content.split()[2:]])

    def test_empty_sections_are_skipped(self):
        document = KnowledgeDocument(
            slug="x", title="X", category="GENERAL", content="# Empty\n\n## Also Empty\n"
        )
        self.assertEqual([], HybridSemanticChunker(Mock()).chunk(document))


if __name__ == "__main__":
    unittest.main()
