import unittest
from pathlib import Path
from unittest.mock import Mock

from app.assistant.chunking import HybridSemanticChunker
from app.assistant.schemas import KnowledgeDocument
from app.assistant.source_manifest import KnowledgeManifest


class KnowledgeCorpusTest(unittest.TestCase):
    def test_only_application_help_is_indexed(self):
        root = Path(__file__).resolve().parents[1] / "knowledge"
        manifest = KnowledgeManifest.load(root, root / "sources.json", "test")
        self.assertEqual({p.resolve() for p in (root / "app-help").glob("*.md")},
                         {source.path.resolve() for source in manifest.sources})
        self.assertTrue(manifest.sources)
        embedder = Mock()
        embedder.embed_passages.side_effect = lambda units: [[1.0]] * len(units)
        chunker = HybridSemanticChunker(embedder)
        for source in manifest.sources:
            self.assertEqual("APP_HELP", source.category)
            content = source.path.read_text(encoding="utf-8")
            self.assertNotRegex(content.lower(), r"business|şirket hesabı|çalışma alanı")
            self.assertNotRegex(content.casefold(), r"abonelik|plus ve pro|dönem hakkı|aktif plan")
            if source.slug == "ekspersiz-app-guide":
                self.assertIn("tek seferlik", content)
                self.assertIn("kalıcıdır", content)
                self.assertIn("Satın Almaları Geri Yükle", content)
            chunks = chunker.chunk(KnowledgeDocument(source.slug, source.slug, source.category, content))
            self.assertTrue(chunks)
            self.assertTrue(all(c.content.strip() for c in chunks))
