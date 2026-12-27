# EksperSiz AI Asistan — Dağıtım ve Bilgi Tabanı Yönetimi

## Mevcut yapı

- **Spring Boot API:** JWT, kredi rezervasyonu, kullanıcı araçları, Gemini yanıt üretimi.
- **FastAPI AI servisi:** AI Asistan kapsam yönlendirme, yerel E5 embedding/pgvector RAG ve iki fotoğraflı Gemini hasar analizi.
- **PostgreSQL + pgvector:** Uygulama verileri ve sürümlü, yalnızca küratörlü EksperSiz bilgi tabanı.
- **Railway / Docker:** Backend ve AI servisi ayrı konteynerler; gizli anahtarlar ortam değişkenlerinde.

## Üretime alma kontrol listesi

1. PostgreSQL yedeği al; `vector` eklentisini ve bağlantı yetkilerini doğrula.
2. [V23 yayın planını](../../BUSINESS_REMOVAL_REPORT.md) izleyin. Asistan trafiğini açmadan önce uyumlu planlama ve yanıt üretimi sürümlerini birlikte doğrulayın.
3. AI servis imajını dağıt. İmaj `intfloat/multilingual-e5-small` embedding modelini önceden içerir; üretimde `ASSISTANT_EMBEDDING_LOCAL_ONLY=true` olmalıdır.
4. `/health` yanıtında servis `UP` olmalıdır. Hasar analizi `damageAnalysis` alanı yapılandırmaya göre `READY` veya `UNAVAILABLE` döner; `/api/v1/vision/readiness` ile ayrıca kontrol edilir. `GEMINI_API_KEY` ve açık `DAMAGE_ANALYSIS_ENABLED` gerekir; readiness ücretli çağrı yapmaz. Görüntü ağırlığı sağlanmaz; PyTorch asistan embedding modeli için korunur.
5. Bilgi tabanını **uygulama başlangıcında değil**, ayrı yönetim/dağıtım adımı olarak işle:
   ```bash
   cd ai-service
   python scripts/ingest_assistant_knowledge.py --source-version individual-20261228
   ```
6. `GET /health` ile AI servisinin temel sağlığını doğrula.
7. `GET /api/v1/assistant/readiness` ile pgvector, aktif belge/parça ve **384 boyutlu embedding** hazırlığını doğrula.
8. Kapsam dışı, uygulama bilgisi (RAG), kamuya açık otomotiv bilgisi (Google Search), yetkili araç verisi ve kredi rezervasyonu akışlarını smoke-test et.
9. React Native AI Asistan ekranını yalnızca ilgili servisler hazırken kullanıcıya sun.

## Bilgi kaynağı ekleme ve güncelleme

- Dosyaları `ai-service/knowledge` altına yerleştir; `knowledge/sources.json` manifestini güncelle.
- Güncel `source_manifest.py` yalnızca **`APP_HELP`** bilgi kaynağını ingest etmeye izin verir. Genel otomotiv bilgisini bu özel vektör tabanına eklemeyin.
- Markdown ve desteklenen PDF belgeleri parser üzerinden işlenebilir; kaynak kimliği, sürüm, yetki düzeyi ve metadata doğrulanır.
- İçerik hash'i değişmeyen belgeler yeniden işlenmez; güncellenen kaynaklar sürümlenir, önceki aktif sürüm `SUPERSEDED` olur.
- Manifestte etkin kaynak bulunmuyorsa veya kaynak boşsa işlem, bilgi tabanını topluca emekliye ayırmamak için hata verir.
- Kullanıcıların özel araç, analiz veya hesap verilerini bilgi tabanına ingest etmeyin.
- Ingestion sonrası readiness ve örnek sorularla yanıt kalitesini tekrar doğrulayın.

## Önemli ortam değişkenleri

| Değişken | Amaç |
| --- | --- |
| `DATABASE_URL` | AI servisi pgvector/PostgreSQL bağlantısı |
| `AI_SERVICE_BASE_URL` | Spring Boot → FastAPI adresi |
| `GEMINI_API_KEY` | Yönlendirme ve yanıt üretimi |
| `ASSISTANT_ROUTER_MODEL` | Kapsam modeli; varsayılan `gemini-3.5-flash-lite` |
| `ASSISTANT_ROUTER_TIMEOUT_SECONDS` | Kapsam modeli zaman aşımı; varsayılan 8 sn |
| `ASSISTANT_EMBEDDING_MODEL` | Varsayılan `intfloat/multilingual-e5-small` |
| `ASSISTANT_EMBEDDING_LOCAL_ONLY` | Üretimde yerel embedding modeli |
| `KNOWLEDGE_SOURCE_VERSION` | Bilgi kaynağı sürümü |
| `ASSISTANT_CHUNK_TARGET_TOKENS` | Parça hedefi; 420 |
| `ASSISTANT_CHUNK_MIN_TOKENS` / `ASSISTANT_CHUNK_MAX_TOKENS` | 120 / 560 |
| `ASSISTANT_CHUNK_SIMILARITY_THRESHOLD` | 0.72 |
| `ASSISTANT_RETRIEVAL_CANDIDATE_K` / `ASSISTANT_RETRIEVAL_FINAL_K` | 8 / 4 |
| `ASSISTANT_RETRIEVAL_MIN_SIMILARITY` | 0.55 |
| `ASSISTANT_EVIDENCE_MIN_SIMILARITY` | 0.62 |
| `AI_ASSISTANT_USAGE_ZONE` | Eski kullanım kayıtlarının zaman dilimi,  `Europe/Istanbul` |
| `AI_ASSISTANT_RESERVATION_TTL` | Eski kota rezervasyonları için `PT5M`. Cüzdan rezervasyonu 10 dakikadır. |

Backend'in PostgreSQL kimlik bilgileri, JWT sırrı ve diğer entegrasyon anahtarları da ortamdan sağlanmalıdır; gerçek sırları GitHub'a yazmayın.

## Test ve geri alma

- AI birim testleri: `cd ai-service && python -m unittest discover -s tests -v`.
- Backend: `./mvnw test`; mobil: `cd mobile-rn && npm run typecheck && npm run lint && npm test -- --ci && npm run test:ci-scripts`.
- Örnek değerlendirme senaryoları: [evaluation-v1.jsonl](evaluation-v1.jsonl); bu dosya **test verisidir**, tek başına otomatik test çalıştırmaz.
- V23 sonrasında yalnız uyumlu servis sürümlerini kullanın. Bilgi tabanı sürümlerini ayrıca değerlendirin. Eski belgeler `SUPERSEDED` olarak saklanır; otomatik tek komutluk geri alma varsayılmamalıdır.
- Hasar analizi `/health` kontrolünü RAG readiness'e bağlama; bir bileşendeki sorun diğerinin sağlık sonucunu gizlememeli.
- Trafik artarsa AI Asistan ve hasar analizi ayrı servisler hâline getirilebilir; bu **gelecekteki ölçeklendirme seçeneğidir**, mevcut kurulum değildir.
