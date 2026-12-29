# EksperSiz

**Yapay zekâ destekli araç hasar ön değerlendirmesi, raporlama ve araç yönetimi platformu.**

**Google Play:** [EksperSiz](https://play.google.com/store/apps/details?id=com.gorkem.ekspersiz) · **Mobil kaynak:** [`mobile-rn/`](mobile-rn/README.md)

React Native/Expo mobil uygulaması, Java/Spring Boot API'si ve Python/FastAPI AI servisini birleştirir. Mevcut analizlerden açıklayıcı raporlar üretir ve araç sahiplerine kayıt, bakım, hatırlatma ve otomotiv odaklı AI Asistan özellikleri sunar. Yeni hasar analizinde genel görünüm ve yakın detay fotoğrafları Gemini tarafından birlikte değerlendirilir; görsel yorum fiziksel ekspertiz yerine geçmez.

<p align="center">
  <img src="docs/screenshots/home.jpeg" width="23%" alt="Ana ekran" />
  <img src="docs/screenshots/ai-analysis.jpeg" width="23%" alt="Hasar analizi" />
  <img src="docs/screenshots/report.jpeg" width="23%" alt="Rapor" />
  <img src="docs/screenshots/ai-assistant.jpeg" width="23%" alt="AI Asistan" />
</p>

Ekran görselleri önceki Flutter sürümünün tarihsel örnekleridir; güncel RN arayüz kanıtları [migration görsel kaydındadır](docs/migration/VISUAL_PARITY.md).

## Özellikler

- **Hasar analizi:** İki ayrı fotoğrafla Gemini görsel değerlendirmesi; görünür hasar türü, etkilenen parçalar, şiddet ve olası onarım. Belirsiz/yetersiz fotoğraflarda ek kanıt istenir.
- **Rapor ve tutanak:** Görsel bulgulardan yerel hasar anlatımı ve Gemini fiyat tahmini; isteğe bağlı Google Search kaynaklarıyla desteklenen onarım maliyet aralıkları, analiz geçmişi ve PDF tutanağı.
- **Araç yönetimi:** Araç profilleri, kilometre/bakım kayıtları, muayene ve bakım hatırlatmaları, birleşik araç geçmişi.
- **AI Asistan:** Araç, bakım ve muayene soruları; uygulama bilgi tabanı; yetkili kullanıcının araç, hasar ve hatırlatma kayıtları; Türkçe sesli giriş.
- **Entegrasyonlar:** Yakındaki servisler (Google Maps/Places), uygulama içi ve FCM bildirimleri, e-posta/Google ile giriş.
- **Krediler ve Paketler** — Kalıcı analiz ve asistan kredileri, kalıcı ek araç slotları RevenueCat doğrulamasıyla yönetilir.

## Sistem mimarisi

```mermaid
flowchart TB
    Mobile["React Native / Expo Mobil Uygulama"]
    API["Spring Boot API<br/>Kimlik · İş kuralları · Kota"]
    DB[("PostgreSQL<br/>Flyway + pgvector")]
    AI["FastAPI<br/>İki fotoğraf · RAG · Yönlendirme"]
    Gemini["Google Gemini<br/>Yanıt ve rapor üretimi"]
    External["RevenueCat · Google Places<br/>Firebase · Brevo"]

    Mobile -->|"HTTPS / JWT"| API
    API --> DB
    API -->|"İki fotoğraf / asistan isteği"| AI
    AI -->|"RAG araması"| DB
    AI -->|"Tek görsel analiz / kapsam sınıflandırması"| Gemini
    API -->|"Yanıt / rapor"| Gemini
    API --> External
```

**Mimari kararlar:** React Native/Expo, mobil arayüzü özellik bazlı modüllere ayırır; Spring Boot kimlik doğrulama, veri sahipliği, ödeme ve iş kurallarının otoritesidir. Python/FastAPI, asistan yönlendirmesini ve bilgi erişimini API katmanından ayırır. PostgreSQL + pgvector, uygulama verileri ve vektör araması için ayrı bir vektör veritabanı hizmeti gereksinimini azaltır. Backend ve AI servisi Docker ile Railway üzerinde ayrı dağıtılır.

## AI mimarisi

### İki fotoğrafla hasar değerlendirmesi

Kullanıcı, hasarın bulunduğu araç parçasını gösteren **genel görünüm** ile aynı hasarın **yakın detayını** ekler.
FastAPI, boyut/format/çözünürlük kontrolü ve EXIF temizliğinin ardından iki görseli tek
`gemini-3.8-flash` isteğinde işler. Native JSON Schema çıktısı Python ve Java'da bağımsız doğrulanır.
Hasar derecesi `MINOR / MODERATE / SEVERE / UNKNOWN` olabilir; parça değişimi kesinleştirilmez.
Yeni bulgulara dedektör kutuları veya güven yüzdeleri eklenmez.

Spring Boot, kredi rezervasyonu, yetki, geçmiş, rapor ve fiyat tahmini sorumluluğunu korur.
Görsel analizden sonra mevcut Gemini fiyat araştırması/tahmini kullanılır; rapor anlatımı yerel oluşturulur.
Belirsiz/başarısız analizlerde kredi tamamlanmaz; rapor hatasından sonra tekrar yalnız raporu üretir.
Eski kayıt ve PDF'ler okunmaya devam eder. Yerel görsel model, eğitim veri seti ve inference ağırlığı kalmaz.

Analiz, test e-postası kısıtı olmadan kullanıcının araçları ve mevcut kredileri kapsamında açıktır.
Hasar Analiz Raporu; şiddet, parça bazında bulgu/onarım ve maliyet aralığını tek ekranda birleştirir.
Uzun anlatım açılabilir ayrıntılarda korunur; PDF paylaşımı ve ayrı Hasar Durum Tutanağı kullanılabilir.
Sunucudaki `DAMAGE_ANALYSIS_ENABLED=false` bakım anahtarı korunur.
[Genel erişim, doğrulama ve Railway yayın sırası](docs/GEMINI_GENERAL_ACCESS_REPORT_UX.md).

[Mimari, yapılandırma, sözleşme, gizlilik ve testler](docs/GEMINI_VISION_ANALYSIS.md).

### Kaynağa göre yönlendirilen AI Asistan

```mermaid
flowchart TB
    Q["Kullanıcı sorusu"] --> Auth["Spring Boot<br/>Yetki ve kredi rezervasyonu"]
    Auth --> Router["Gemini Flash-Lite<br/>Kapsam ve kaynak yönlendirme"]
    Router -->|"APP_KNOWLEDGE"| RAG["Yerel E5 embedding<br/>pgvector RAG"]
    Router -->|"PUBLIC_WEB"| Web["Gemini<br/>Google Search"]
    Router -->|"USER_DATA"| Tools["Yetkilendirilmiş backend araçları"]
    Router -->|"Kapsam dışı / eksik bilgi"| Stop["Sabit yanıt / açıklama isteği"]
    RAG -->|"Yeterli kanıt"| Answer["Gemini yanıt üretimi"]
    RAG -->|"Yetersiz kanıt"| Stop
    Tools --> Answer
    Web --> Done["Kullanıcı yanıtı"]
    Answer --> Done
```

Spring Boot ilk model çağrısından önce kredi ayırır. Başarılı yanıt bir kredi tüketir. Hata, açıklama isteği veya kapsam dışı soruda kredi serbest bırakılır. Yalnızca uygulama bilgisi RAG üzerinden alınır. Kişisel verilere yetkili sunucu araçları erişir.

Ayrıntılar: [AI Asistan mimarisi](docs/ai-assistant/ARCHITECTURE.md).

### Onarım fiyatı tahmini

Fiyat hesaplaması yalnızca Gemini'nin görsel bulguları, önerilen işlem, araç ve şehir bilgilerini kullanır. Backend, varsayılan olarak Google Search grounding ile güncel fiyat örnekleri arar; **yalnızca gerçek web kaynakları dönerse** bu özeti ikinci Gemini çağrısındaki yapılandırılmış fiyat tahminine dahil eder. Doğrulanmış web referansı yoksa veya arama başarısızsa genel piyasa bilgilerine dayalı tahmine döner; güncel fiyat doğrulaması iddia etmez. Parça bazında mükerrer maliyet yazılmaması istenir, farklı fiyat düzeylerini çarpıtabilecek sabit 10.000 TL fiyat aralığı sınırı kullanılmaz. Bunlar yine teklif değil tahmindir.

`PRICE_WEB_SEARCH_ENABLED=false` ile fiyatlar için ekstra Google Search çağrısı kapatılabilir; kapalıyken sistem eskisi gibi tek Gemini çağrısıyla fiyat üretir. Açıkken **başarılı aramada iki Gemini çağrısı ve potansiyel Google Search sorgu ücreti** vardır (özellikle aramalar çok sayıda sorgu çalıştırırsa). Arama maliyetleri, gecikme, kaynak doğruluğu ve yerel servis teklifleriyle sapma izlenmelidir. Asistanın genel web araması bu ayardan bağımsızdır. Üretim için aynı araç/hasar/şehir senaryolarında karşılaştırmalı doğrulama yapılmalıdır.

## Güvenlik ve veri bütünlüğü

- **Kimlik ve yetki** — JWT, Spring Security, BCrypt, Google ID token doğrulaması ve kayıt sahipliği denetimi.
- **AI veri izolasyonu:** LLM'e doğrudan veritabanı erişimi verilmez; kullanıcıya özel sorgular sunucu tarafında yetkilendirilir. Kaynak metinleri ve sohbet geçmişi güvenilmeyen girdi kabul edilir.
- **Ödeme ve kota:** RevenueCat doğrulama/senkronizasyonu, mükerrer işlem koruması, kredi bakiyesi ve eşzamanlı AI soru rezervasyonları.
- **Veri yönetimi:** Flyway şema sürümleme, görsel yükleme doğrulaması, sürümlü bilgi tabanı ingest süreci ve tutanaklar için SHA-256 içerik özeti.

## Maliyet ve ölçeklenebilirlik yaklaşımı

| Karar | Amaç / ödünleşim |
| --- | --- |
| Flash-Lite ile erken kapsam kontrolü | Konu dışı sorularda ana Gemini yanıt çağrısını önler; sınıflandırmanın kendisi de ücretli bir API çağrısıdır. |
| Yerel embedding + pgvector | Harici embedding ve ayrı vektör veritabanı hizmetlerine bağımlılığı azaltır; CPU/RAM ve PostgreSQL kapasitesi izlenmelidir. |
| Kanıt eşiği ve sınırlı RAG bağlamı | Gereksiz üretimi ve prompt boyutunu sınırlar; yetersiz kanıtta yanıt uydurulmaz. |
| Sunucu taraflı kota ve rezervasyon | Kontrolsüz kullanım ve eşzamanlı kota aşımını sınırlar. |
| Ayrı Spring Boot / FastAPI servisleri | İş yükleri bağımsız yönetilebilir; artan trafikte AI çıkarımı için ayrı worker/altyapı gerekebilir. |

**Korunan optimizasyonlar:** E5 embedding ve RAG retriever ihtiyaç anında tek sefer yüklenir; JVM heap sınırlandırması korunur. Ayrıntılar için [optimizasyon kayıtları](docs/cost/OPTIMIZATIONS.md).

## Teknolojiler

| Katman | Teknolojiler |
| --- | --- |
| Mobil | React Native, Expo, TypeScript, Expo Router, Google Sign-In, Firebase Messaging, Google Maps, RevenueCat |
| Backend | Java 21, Spring Boot 4.1, Spring Security, JPA, Flyway |
| AI/ML | Python, FastAPI, Google Gemini Vision, SentenceTransformers / E5, pgvector |
| Veri | PostgreSQL, pgvector |
| Dağıtım ve entegrasyon | Docker, Railway, Google Play, Google Places, Brevo |

## Hesap ve kullanım hakları

Her kullanıcı kendi araçlarını, raporlarını, hatırlatıcılarını ve satın alımlarını yönetir.
Her kullanıcının `user:{id}` hesabında analiz kredileri, asistan kredileri ve kalıcı ek araç slotları ayrı izlenir.
Krediler tek seferlik satın alınır. Aylık yenileme yoktur.

[Kredi sistemi](docs/billing/CREDIT_SYSTEM.md) · [Geçiş ve yayın planı](docs/billing/CREDIT_ONLY_ROLLOUT.md)

## Geliştirme ve test

**Gereksinimler:** Java 21, Node (`mobile-rn/.nvmrc`), Android SDK / macOS için Xcode, Python 3.12, PostgreSQL/pgvector ve ilgili servis kimlik bilgileri. Hasar modeli ağırlığı gerekli değildir.

```bash
# Backend
./mvnw test

# Mobil (mobile-rn dizininde)
cd mobile-rn
npm ci
npm run typecheck
npm run lint
npm test -- --ci
npm run test:ci-scripts
npm run check:config
npm run audit:ci
cd ..

# AI servisi (ai-service dizininde)
pip install -r requirements.txt
python -m unittest discover -s tests
```

Yerel çalıştırma için backend ve AI servisinin ortam değişkenleri (`DATABASE_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`, `AI_SERVICE_BASE_URL`, `GEMINI_API_KEY` vb.) tanımlanmalıdır. Harita, ödeme, Google girişi, e-posta ve bildirim entegrasyonları ayrıca yapılandırma gerektirir. Bu komutlar **testlerin çalıştırılma yoludur**; bu README güncellemesinde test sonucu iddia edilmez.

## Dokümantasyon ve depo yapısı

- [Mobil uygulama](mobile-rn/README.md) — React Native/Expo geliştirme, native smoke testleri ve servis ayarları
- [Android release](docs/production/ANDROID_RELEASE.md) — mevcut Play kimliği ve upload key ile RN yayın akışı
- [Flutter son temizlik kaydı](docs/migration/FLUTTER_CLEANUP.md) — kaldırılan araçlar, korunan uyumluluk ve kalan tarihsel referanslar
- [AI servis](ai-service/README.md) — Gemini hasar analizi, asistan, embedding/RAG ve test
- [AI Asistan mimarisi](docs/ai-assistant/ARCHITECTURE.md) — yönlendirme, RAG, yetkili araçlar ve kota
- [AI Asistan dağıtımı](docs/ai-assistant/DEPLOYMENT.md) — Docker, bilgi tabanı ingest ve readiness
- [AI Asistan değerlendirme senaryoları](docs/ai-assistant/evaluation-v1.jsonl)
- [Railway günlük hatırlatma cron tasarımı](docs/REMINDER_CRON.md) — uyuyan backend için güvenli tetikleme, dağıtım ve kontrol
- [Railway maliyet ve bellek optimizasyon kayıtları](docs/cost/OPTIMIZATIONS.md) — kararlar, deneyler, geçerli ayarlar ve izlenecek metrikler

`src/` Spring Boot API'sini, `mobile-rn/` etkin React Native/Expo istemcisini, `ai-service/` Gemini ve asistan servisini, `docs/` teknik belgeleri ve ekran görüntülerini içerir. Eski Flutter `mobile/` kaynak ağacı [PR #49](https://github.com/GorkemErtas/ekspersiz/pull/49) ile depodan kaldırılmıştır; tarihsel kaynak ve değişiklikler Git geçmişinde korunur.

Mobil Inter/Roboto fontları, Material Icons ve lisansları `mobile-rn/assets/fonts/` içinde bağımsızdır. FCM geçişinde önceki kurulumun token temizliği ve onboarding işareti uyumluluğu korunur. Java/Python bağımlılıkları `ops/security/audit_dependencies.py --fail-on-findings`, RN lockfile'ı `npm run audit:ci` ile denetlenir; registry/OSV erişim hataları başarılı sonuç sayılmaz.

> **Sorumluluk reddi:** AI hasar tespiti ve üretilen raporlar bilgilendirme amaçlı ön değerlendirmelerdir; profesyonel ekspertiz, mekanik inceleme veya resmî hasar tespitinin yerine geçmez.

---

**Geliştirici:** Görkem Ertaş · Yazılım Mühendisi · Full-Stack & AI/ML

Copyright © 2026 Görkem Ertaş. All rights reserved.
