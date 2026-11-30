import tempfile
import unittest
from pathlib import Path

from app.assistant.document_parser import DocumentParserRegistry, MarkdownDocumentParser


class AssistantDocumentParserTest(unittest.TestCase):
    def test_markdown_parser_extracts_title_and_content(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "brake.md"
            path.write_text("# Fren Bakımı\n\nBalataları düzenli kontrol edin.", encoding="utf-8")

            parsed = MarkdownDocumentParser().parse(path)

            self.assertEqual("Fren Bakımı", parsed.title)
            self.assertIn("Balataları", parsed.content)

    def test_registry_rejects_unsupported_source(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "source.csv"
            path.write_text("a,b", encoding="utf-8")

            with self.assertRaises(ValueError):
                DocumentParserRegistry().parse(path)

    def test_pdf_ingestion_preserves_metadata_page_markers_and_text(self):
        from pypdf import PdfWriter
        from pypdf.generic import DictionaryObject, NameObject, DecodedStreamObject

        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "maintenance.pdf"
            writer = PdfWriter()
            writer.add_metadata({"/Title": "Brake Maintenance"})
            for text in ("Inspect brake pads.", "Check fluid level."):
                page = writer.add_blank_page(width=612, height=792)
                font = DictionaryObject({
                    NameObject("/Type"): NameObject("/Font"),
                    NameObject("/Subtype"): NameObject("/Type1"),
                    NameObject("/BaseFont"): NameObject("/Helvetica"),
                })
                page[NameObject("/Resources")] = DictionaryObject({
                    NameObject("/Font"): DictionaryObject({NameObject("/F1"): font}),
                })
                content = DecodedStreamObject()
                content.set_data(f"BT /F1 12 Tf 72 720 Td ({text}) Tj ET".encode("ascii"))
                page[NameObject("/Contents")] = writer._add_object(content)
            writer.write(path)

            parsed = DocumentParserRegistry().parse(path)

            self.assertEqual("Brake Maintenance", parsed.title)
            self.assertEqual("## Page 1\n\nInspect brake pads.\n\n## Page 2\n\nCheck fluid level.", parsed.content)


if __name__ == "__main__":
    unittest.main()
