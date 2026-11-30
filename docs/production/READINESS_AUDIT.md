# Production readiness audit — 30 Ekim 2026

**30 Kasım 2026 güncellemesi:** Bu dosyadaki eski dependency/istisna durumu
[bağımlılık güvenliği düzeltmesi](#dependency-security-2026-11-30) ile güncellenmiştir.
Tarihsel incelemenin diğer bulguları bu dependency PR'ı kapsamında kapatılmış sayılmaz.

Bu rapor `e74a537` audit çalışmasının kaydıdır. Sonraki Android production hazırlığı, koşullu build koruması, mevcut upload key ve sürüm/servis eşleştirmeleri [ANDROID_RELEASE.md](ANDROID_RELEASE.md) içinde güncellenir. Aşağıdaki eski "production build engelli" bulgusu artık bu koşullu akışla ele alınır; fiziksel cihaz/mağaza kabulü hâlâ yayın kapısıdır.

Karar: **henüz production yayınına hazır değil.** Kritik yerel düzeltmeler uygulandı; mağaza, gerçek cihaz ve staging kabul kapıları açık. Production build koruması kaldırılmadı.

Başlangıç: güncel `origin/master`, `f740b1c` (PR #41 merge). Çalışma branch'i: `audit/production-readiness-rn`. Flutter, Spring Boot, FastAPI ve PostgreSQL mimarisi korundu. Production veritabanı, Railway, RevenueCat dashboard ve Play Console değiştirilmedi. Gerçek ödeme, ücretli Gemini isteği, merge veya deploy yapılmadı.

## Önem derecesine göre bulgular

Native derlemede ayrıca iki önemli eksik doğrulandı ve düzeltildi: **P1 — ImagePicker `microphonePermission: false`, STT plugin'i izin eklese bile birleşmiş manifestten `RECORD_AUDIO` iznini kaldırıyordu.** Ortak mikrofon ihtiyacı açıkça tanımlandı; gerçek merged manifest CI'da kontrol edilir. **P2 — Expo splash plugin'i API 33'e ait `windowSplashScreenBehavior` öğesini tüm sürümlere yazıyor ve Android lint'i düşürüyordu.** Kalıcı config plugin'i bu öğeyi `values-v33` içine taşır; her iki tema tüm ortak tasarım öğelerini korur. Lint kapatılmadı, minSdk veya Expo sürümü yükseltilmedi.

| Öncelik              | Bulgu ve etkisi                                                                                                                                                                                                                                                                                   | Durum / yayın koşulu                                                                                                                                                                                                                                                                                                               |
| -------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| P0 / yayın kapısı    | Expo yalnızca `.dev` uygulama kimliğiyle yapılandırılmış. `APP_VARIANT=production` bilinçli olarak hata veriyor. Flutter'dan mağaza içi güncelleme için paket, imza, versionCode, OAuth/Firebase/Integrity kimlikleri ayrıca onaylanmalı. Development cleartext politikası release'e taşınmamalı. | Korundu ve otomatik test edildi. Bu görevde açılmayacak.                                                                                                                                                                                                                                                                           |
| P1                   | Belirsiz abonelik ödemesi kalıcı kaydedilmiyordu. Kredi günlüğü workspace/şirket değişiminde farklı anahtardan okunuyordu. Yeniden ödeme ekranı veya yeni purchase intent, hâlâ bekleyen işlemin şirket atfını etkileyebilirdi.                                                                   | Düzeltildi: kullanıcı bazında SecureStore günlüğü, ödeme öncesinde kalıcı kayıt, abonelik pending/cancel/sunucu gecikmesi yönetimi. Backend onayı olmadan günlük temizlenmez.                                                                                                                                                      |
| P1                   | Uygunluk kontrolü iki POST'u paralel gönderiyordu. Backend ortak `validation:<inspectionId>` rezervasyonu ve FastAPI `BoundedSemaphore(1)` kullanıyor. Sonuçlardan biri çakışma/429 ile reddedilebilir.                                                                                           | Düzeltildi: genel görünüm ve detay sırayla kontrol edilir; ilk hata ikinci isteği başlatmaz. Bu endpoint'ler ücretli Gemini çağrısı yapmaz.                                                                                                                                                                                        |
| P1                   | Logout'ta yalnızca backend DELETE deneniyordu; yeniden başlatmada yerel kayıt yoksa hiçbir temizleme yapılmıyordu. JWT 401 ile kapanınca da profil butonu çalışmıyordu.                                                                                                                           | Düzeltildi: native FCM auto-init kapatılır, token silinir; kimlik kaybı da temizlemeyi başlatır. Token işlemleri sıraya alınır; eski hesabın geç silme işlemi yeni hesabın token'ını silemez. Yerel logout en çok 5 saniye bekler. İki servis de erişilemezse anlık uzaktan iptal garanti edilemez; aşağıdaki kabul testi zorunlu. |
| P1                   | Gerçek mağaza pending, restore/transfer, webhook tekrarları ve şirket üyeliği bitişi uçtan uca doğrulanmamış. Mock testleri ledger/PostgreSQL entegrasyonu yerine geçmez.                                                                                                                         | Açık yayın engeli: staging + mağaza sandbox + iki hesap kabul matrisi.                                                                                                                                                                                                                                                             |
| P1                   | iOS native/Swift derlemesi ve cihaz entegrasyonu bu Windows ortamında yapılamıyor.                                                                                                                                                                                                                | iOS yayımlanacaksa açık yayın engeli. iOS JS export'unun geçmesi native başarı sayılmaz.                                                                                                                                                                                                                                           |
| P2                   | Google SDK önceki hesabını JWT logout'tan sonra saklayabiliyor; eski Play Services bekleyişi yeni oturumda hesap seçimi açabiliyordu.                                                                                                                                                             | Düzeltildi: açık Google girişinde yerel hesap seçimi sıfırlanır, aynı anda tek native giriş açılır, bekleyiş sonrası generation denetlenir. Google erişim yetkisi uzaktan iptal edilmez.                                                                                                                                           |
| P2                   | Profil yenilemesiyle Business erişimi bitince Personal'a düşülüyor ancak tercih saklanmıyordu. Sonraki girişte şirket seçimi geri gelebilirdi.                                                                                                                                                    | Düzeltildi: güvenli Personal tercihi kalıcı; üyelik ve JWT korunur.                                                                                                                                                                                                                                                                |
| P2                   | Tutanak PDF'i farklı bir inspection nesnesiyle çağrılabilir veya checksum eksikse kontrol atlanabilirdi.                                                                                                                                                                                          | Düzeltildi: inspection kimlikleri ve 64 hex SHA-256 zorunlu; uyuşmayan snapshot paylaşılmaz. Eski/bozuk finalized kayda sahte checksum eklenmemeli; sunucu verisi araştırılmalı.                                                                                                                                                   |
| P2                   | Play native update task'i için süre sınırı yoktu; başlangıç süresiz bekleyebilirdi. Mağaza fallback'i development uygulamasından production sayfasını açıyordu.                                                                                                                                   | Düzeltildi: 5 saniyede backend politikasına fallback; devam eden immediate update yeniden başlatılabilir; yüklenen uygulamanın package ID'si kullanılır. Gerçek Play dağıtımı testi açık.                                                                                                                                          |
| P2 / güvenlik takibi | npm audit: **3 high, 15 low**; high zinciri Expo CLI → Zod.                                                                                                                                                                                                                                       | SDK uyumunu bozacak major zorlaması yapılmadı. Süreli CI istisnası ve runtime bundle kapısı eklendi; ayrıntılar aşağıda.                                                                                                                                                                                                           |

P0 burada mevcut korumanın yayın engeli olduğunu belirtir. P1 kullanıcı/veri/ödeme doğruluğunu etkileyen veya henüz kanıtlanmamış zorunlu kabul adımlarıdır. P2 yayın değerlendirmesinde izlenecek güvenlik ve dayanıklılık riskleridir. Düzeltilen bulguların mağaza/cihaz doğrulaması hâlâ gerekir.

## Flutter / React Native karşılaştırması

Referanslar: `mobile/lib`, Android manifest/Gradle/Kotlin; RN `app`, `src/core`, `src/features`, `src/platform`, `modules/ekspersiz-native`; Spring controller/DTO/workspace/billing/inspection kodları ve FastAPI vision sınırı. [Flutter envanteri](../migration/flutter-inventory.json) 26 ekranı listeler. Envanter veya önceki görsel kayıtlar tek başına canlı servis eşdeğerliği kanıtı değildir.

| Alan                    | Karşılaştırılan sözleşme / akış                                                                                                                                                                   | Sonuç ve sınır                                                                                                                                                                                                                                            |
| ----------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Kimlik                  | `/auth/login`, `/google`, `/me`, kayıt/doğrulama/şifre sıfırlama/değiştirme/silme. Login `userId`, profil `id`; backend JWT kullanılır.                                                           | Akışlar mevcut. SecureStore yazımları seri, geç 401 token rotation sonrası yeni oturumu kapatamaz. Backend'de refresh-token sözleşmesi yok; JWT bitince yeniden giriş gerekir. Google ID token doğrudan API erişimi vermez.                               |
| Workspace               | `X-Workspace`, response echo, `/workspace` içindeki userId/businessId/type; `workspaceAvailable && workspaceAccessStatus == ACTIVE`, OWNER/MEMBER.                                                | Üyelik veya BUSINESS plan tek başına erişim vermiyor. Hesap/rol/şirket/erişim değişimi query cache, navigasyon ve özel dosyaları temizliyor. Genel 403 üyeliği silmiyor; özel `WORKSPACE_UNAVAILABLE` Personal'a düşürüyor.                               |
| Araç / bakım            | Araç CRUD/primary, overview/history, bakım ve hatırlatıcı CRUD/completion, tipler, kilometre/aralık/kaynak tarih/ilk muayene.                                                                     | Endpoint ve alan aktarımı mevcut; tarih ve düzenleme payload regresyonları var. Büyük gerçek filo ve saat dilimi cihaz matrisi ayrıca gerekli.                                                                                                            |
| Hasar analizi           | Create, `image` multipart alanı, detail → context yükleme sırası, `requireContext=true`, isteğe bağlı FRONT/REAR. Status/reportStatus/analysisOutcome/visualFindings ve HITL/legacy rapor ayrımı. | Her iki uygulama da mevcut iki fotoğraf sözleşmesini kullanıyor. RN multipart testi gerçek Expo File serileştirmesini doğruluyor. Eksik kritik ana ekran/akış saptanmadı; hatalı paralel kalite kontrolü düzeltildi.                                      |
| Analiz / rapor maliyeti | Explicit analiz POST, durum GET/poll, mevcut completed/processing sonucu, rapor ve manuel regenerate.                                                                                             | Mount'ta ücretli POST yok; otomatik retry yok; aynı iş paylaşılır; yanıt kaybı GET ile kurtarılır. Backend tamamlanmış raporu yeniden üretmeden döndürebiliyor. Gemini provider belirsiz timeout/5xx'i otomatik tekrarlamıyor; açık 429 retry'si sınırlı. |
| AI Asistan              | `/ai-assistant/entitlement`, `/chat`, vehicleId, requestId, son 6 mesaj ve 2000 UTF-16 history sınırı, STT/Markdown.                                                                              | Mevcut akış korunuyor. Aynı başarısız payload'ın ekran içi tekrarında requestId korunur; otomatik ücretli istek yok. Yeni süreç/ekran sonrası asistan pending ID kalıcı değildir; uygulamayı kapatma senaryosu ayrıca kabul edilmeli.                     |
| Kredi / Business        | `/billing`, `/billing/sync`, `/credits`, purchase-intents ve purchases confirmation; native fiyat/SKU/package; şirket kurma/davet/katıl/üye çıkar.                                                | Backend billingCustomerId kullanılır; native entitlement kredi veya şirket yetkisi vermez. Plan değişiminde eski SKU bilinmiyorsa yeni bağımsız abonelik açılmaz. İptal yönetim sayfasına gider; erişim dönem sonuna kadar backend kararıyla sürer.       |
| Bildirim                | Liste/unread/read/read-all, FCM token POST/DELETE ve ANDROID/IOS platformu.                                                                                                                       | Akışlar mevcut. Aynı kullanıcının aynı token'ı yalnızca workspace değişti diye tekrar POST edilmez. Foreground, background, cold start ve offline logout cihaz testi gerekli.                                                                             |
| PDF / tutanak           | Taslak/finalize, immutable snapshot, SHA-256, Türkçe Roboto, A4/çok sayfa, native paylaşım.                                                                                                       | UI ve belge düzeni değiştirilmedi; doğrulama sıkılaştırıldı. Fotoğraflar yeniden yetkilendirilir; dış HTML/uzak PDF asset'i çalıştırılmaz. Hash dijital imza değildir.                                                                                    |
| Onboarding / görünüm    | Native kurulum işareti, orijinal rehber varlıkları, temalar, ana sekmeler ve responsive kabuk.                                                                                                    | UI tasarımı değiştirilmedi. Mevcut görsel kabul kaydı geçerli referans; bu audit tüm ekranların yeni cihaz görüntülerini üretmedi.                                                                                                                        |

### Gemini çağrı sayısı

Maliyet ayrımı: tek mobil `/analyze` POST'u tek toplam Gemini çağrısı demek değildir. FastAPI vision aşaması iki fotoğrafı **bir** multimodal çağrıda değerlendirir. Spring `GeminiInspectionReportService` hasarlı araç için ayrıca **bir fiyat tahmini** ve web search açıksa **bir grounding isteği** yapar; yani başarılı olağan akış yapılandırmaya göre 2–3 sağlayıcı çağrısı içerebilir. Rapor anlatımı yerel builder ile oluşturulur. Kalite kontrolleri Gemini kullanmaz; tamamlanmış raporu açma/PDF paylaşma bu aşamaları yeniden başlatmaz. Başarısız fiyat raporunu kullanıcı açıkça yeniden oluşturursa yeni fiyat/arama maliyeti doğabilir. Bu mevcut ürün sözleşmesi değiştirilmedi; gerçek fatura tutarı veya 2–3 çağrının canlı başarı oranı bu görevde ölçülmedi.

### İzinler ve dosya sınırları

Kamera yalnızca açık fotoğraf çekiminde; galeri sistem seçicisi üzerinden. Android geniş storage/media izinleri config'te engellenmiş durumda. Konum foreground; arka plan konumu eklenmedi. Mikrofon/konuşma tanıma yalnızca STT içindir. FCM Android 13+ notification izni ve iOS APNs kaydı gerektirir.

Mevcut native fotoğraf hattı: 40 MiB giriş, 64 MP, en az 256 piksel kenar; sampled/thumbnail decode, EXIF yön düzeltme ve metadata silme, en çok 2048 piksel ve 10 MiB JPEG. JS'te base64 tutulmaz. Authenticated binary indirme 10 MiB; özel fotoğraf disk cache'i 6 dosya / 12 MiB, PDF cache'i 3 dosya ile sınırlı. Oturum sınırında temizlenir. Bunlar kod sınırlarıdır; fiziksel cihazdaki en yüksek bellek tüketiminin ölçüldüğü iddia edilmez.

### Webhook ve çift tahsilat sınırı

Backend kodunda RevenueCat doğrulaması, transaction ownership/idempotency, PostgreSQL advisory lock, environment ayrımı, refund tombstone ve purchase intent'ten şirket cüzdanına atıf mevcut. Bu görev bunları yeniden tasarlamadı. Aynı işlemden iki ledger kredisi oluşmaması, mağazanın iki ayrı işlem başlatmasını tek başına önlemez; bu nedenle istemci günlüğü de zorunludur.

Yeni günlük kullanıcıya bağlıdır; yeni workspace/şirketle aynı unresolved SKU tekrar açılmaz. Cancel kaydı temizler; belirsiz hata, yanlış tipte `confirmed`, gecikmiş webhook ve backend gecikmesi kaydı korur. Güvenli başarı yalnızca `confirmed === true` veya sunucunun beklenen abonelik planıdır. Bilinmeyen işlem destek incelemesi olmadan silinmez. Eski migration client's mevcut seçili workspace günlüğü kopyalanarak taşınır. Eski development kurulumunda artık üye olunmayan farklı bir şirketin günlüğü varsa otomatik keşfedilemez; mağaza işlemleri incelenmeden development verisi temizlenmemeli. Günlük başka cihaza taşınmaz; çok cihaz senaryosu mağaza ve backend kurallarıyla ayrıca doğrulanmalıdır.

## npm audit ve SDK uyumu

Gerçek registry ile doğrulanan sonuç 18 bulgu: 3 high (`zod`, `@expo/cli`, `expo`) ve 15 low. Bunlar üç bağımsız high açık değildir; high kök [Zod bellek tüketimi açığıdır](https://github.com/advisories/GHSA-mrhx-c7xc-m3w5). Kurulu Zod `3.25.76`, Expo CLI `58.1.17` ve CLI'nin ilan ettiği aralık `^3.25.76`. Advisory'nin yaması `4.6.6`; uyumlu bir Zod 3 yaması listelenmiyor. Expo 51'e downgrade veya Zod 4 major override uygulanmadı.

Low kök [deepmerge prototype poisoning](https://github.com/advisories/GHSA-gcqx-w48m-w2h4); advisory'de yama listelenmiyor. Mevcut `@grpc/grpc-js: 1.13.6` override'ı korundu; güncel audit'te gRPC bulgusu yok. Güvenli yama olmadığı için dependency sürümleri/lockfile zorlanarak değiştirilmedi.

`expo` normal dependency olduğundan npm'in prod/dev ayrımı mobil bundle maruziyetini tek başına göstermez. Gerçek Android/iOS Hermes export kaynak haritalarında `zod` ve `deepmerge` yoktur. CLI'den yalnızca `build/metro-require/require.js` bağımsız loader'ı var; bunun dışındaki CLI modülleri de CI runtime kapısında reddedilir. Bu bulgu **mobil runtime'da ilgili açık yollarının bulunmadığına dair kaynak haritası kanıtıdır**, tüm tooling'in güvenli olduğu iddiası değildir. Güvenilmeyen proje config'i veya dışarı açık Metro/CLI üzerinden tooling maruziyeti ayrıca önemlidir.

CI yalnızca bilinen Zod high zincirini **30 Kasım 2026 00:00 UTC'ye kadar** kabul eder. Yeni high/critical, başka package zinciri, geçersiz registry yanıtı veya süresi dolan istisna başarısız olur. Runtime'a ilgili modül eklenmesi ayrıca build'i düşürür. İstisna süresi dolmadan Expo uyumlu yamayı yeniden değerlendirin; tarihi inceleme yapmadan uzatmayın. Registry'ye erişemeyen sandbox'taki ilk “0 bulgu” çıktısı geçerli sonuç kabul edilmedi.

## CI ve yerel doğrulama

Yeni workflow: [mobile-rn-checks.yml](../../.github/workflows/mobile-rn-checks.yml). Node `.nvmrc` (`24.21.0`), `npm ci`, TypeScript strict, sıfır uyarılı ESLint, Jest, CI script testleri, Expo install uyumu, production/secret-key koruma testleri, npm audit, Android+iOS JS export ve runtime maruziyet kontrolü. Ardından JDK 21 + Android SDK 37.0/NDK/CMake ile development ARM64 APK, Android lint, birleşmiş manifest izinleri ve splash kaynakları kontrol edilir. Gerçek servis kimlik bilgileri gerektirmez. Workflow GitHub üzerinde bu görevde tetiklenmedi; ARM64 CI derlemesi yerel x86_64 doğrulamasından ayrıdır.

| Yerel kontrol                   | Sonuç                                                                                                                                                                                                                                                        |
| ------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| TypeScript / ESLint             | Geçti; ESLint sıfır uyarı ile çalıştırıldı.                                                                                                                                                                                                                  |
| RN Jest                         | 17 suite, **111 test geçti**, atlanan/hatalı test yok.                                                                                                                                                                                                       |
| CI script testleri              | **6 geçti**; audit güvenlik kapıları, gerçek manifest izin kontrolü ve API 33 splash kaynaklarının korunması.                                                                                                                                                |
| Expo dependency uyumu           | Gerçek ağ bağlantısıyla `expo install --check`: geçti. Offline sonuç başarı kanıtı sayılmadı.                                                                                                                                                                |
| Development / production config | `.dev` kimlikleri, storage izin engeli, production build reddi ve RevenueCat secret-key reddi geçti.                                                                                                                                                         |
| Android + iOS JS export         | İki platform Hermes export geçti; savunmasız Zod/deepmerge kaynakları yok. iOS native derleme değildir.                                                                                                                                                      |
| Android native                  | Development x86_64 APK + Android lint geçti: 10 dk 11 sn, 1273 task; lint 0 hata / 40 uyarı. Merged manifest ve API 33 splash kaynak kontrolü de geçti. ARM64/iOS native veya release/R8 testi değildir.                                                     |
| Spring Boot                     | 370 test bulundu: **315 geçti, 55 atlandı**, hata yok. Docker / açıkça sağlanan disposable PostgreSQL gerektiren testler geçilmiş sayılmadı.                                                                                                                 |
| FastAPI                         | Flutter optimizer çıktılarıyla `FLUTTER_IMAGE_CONTRACT_DIR` verilerek **69 testin tamamı geçti**, atlanan test yok. Gemini provider mock; gerçek ücretli istek yok. İlk sandbox TemporaryDirectory izin sorunu yerel izinle tekrar çalıştırılarak giderildi. |
| Flutter                         | `flutter analyze --no-pub`: sorun yok. `flutter test --no-pub`: **296 geçti**. Flutter kaynakları değiştirilmedi.                                                                                                                                            |

RN testlerine eklenen kapsam: kalıcı pending abonelik/iptal/sunucu gecikmesi, yanlış confirmation tipi, disk yazma hatası öncesinde ödeme/intent engeli, workspace değişiminde aynı journal; Google hesap seçimi/stale native akış; Business expiry tercihi; seri kalite kontrolü ve ilk hatada durma; tutanak kimliği/hash yokluğu/bozulması; FCM offline/süre sınırı/401/hesap değiştirme sırası; Play task zaman aşımı ve doğru package fallback'i.

Ölçülebilir değişiklikler istek sayısı/sırası ve süre sınırlarıdır: çakışan iki kalite isteği sıraya alınır, aynı workspace geçişinde tekrarlanan cihaz POST'u bastırılır, belirsiz ödemede ikinci native satın alma açılmaz, Play kontrolü ve logout bekleyişi sınırlıdır. Genel memoization/refactoring veya FPS/heap kazancı iddiası yoktur.

Android lint uyarıları: kaldırma talimatı taşıyan storage izinleri (gerçek merged manifestte bulunmuyor), RN/AppCompat şablon kaynakları, kullanılmayan debug kaynakları, yeni Gradle önerisi, API bazlı manifest niteliği ve üretilen launcher ikonlarının biçim/uzantısı. Lint susturulmadı, ikon tasarımı veya SDK sürümü değiştirilmedi. Rapor yerelde `mobile-rn/android/app/build/reports/lint-results-debug.html` içindedir.

## Sizin yapmanız gereken manuel kabul

Bu adımları ayrı staging/test hesaplarında uygulayın; production dashboard/database üzerinde bu audit adına değişiklik yapmayın. Gerçek ödeme yapmayın. Ücretli model çağrısı bu listenin otomatik uygulanacak bir adımı değildir.

1. **Release kimliği ve Flutter güncellemesi:** Play'deki mevcut applicationId, signing/upload key ve son versionCode'u kontrol edin. `.dev` kimliğiyle production güncellemesi yapmayın. İleride ayrı onaylı release hazırlığında HTTPS ve cleartext kapalı manifest, release logging, doğru Firebase/OAuth/Integrity kayıtları gerekir. Mevcut Flutter test kurulumundan yükseltme ve yeniden giriş/onboarding davranışını doğrulayın; RN SecureStore Flutter JWT deposuyla aynı değildir. Kullanıcı verisi sunucudan doğru hesaba gelmeli.
2. **Mağaza sandbox / webhook:** Ürün ve package alias'larını backend kataloğuyla eşleştirin. Kredi ve Business için başarılı sandbox satın alma, iptal, mağaza pending/family approval, bağlantı kesilmesi, uygulamanın native sheet'te öldürülmesi, yeniden açma ve restore deneyin. Aynı SKU ikinci kez açılmamalı; webhook ve `/billing/sync` aynı transaction'ı tek teslim etmeli. Duplicate/out-of-order webhook, refund-before-purchase, refund ve sandbox reddinde doğru environment/cüzdanı kontrol edin. Consumable restore mağazaya göre sınırlı olabilir; mevcut transaction journal silinmemeli. Bekleyen mağaza işleminin sonradan iptali otomatik olarak kanıtlanamıyorsa destek uzlaştırması gerekir.
3. **İki kullanıcı / iki workspace:** A owner ve B member ile Personal/Business araç, rapor, fotoğraf, PDF, asistan ve kredileri kontrol edin. Üye çıkarma, rol/şirket değiştirme ve abonelik dönemi bitişini staging verisiyle uygulayın. Erişim kaybından sonra Business dosyası/cache görünmemeli, Personal açık kalmalı; üyelik otomatik silinmemeli. Bekleyen ödeme sırasında workspace ve hesap değiştirin; eski sonuç yeni cüzdana atanmamalı. Ayrı cihazda restore ve hesabın mağaza sahibiyle uyuşmama durumunu da inceleyin.
4. **Auth:** Gerçek test OAuth SHA-1/clientId ile Google hesap A → logout → hesap B, consent iptali ve Play Services hatası. JWT bitişi/401, şifre değişimi sırasında paralel yanıt ve hesap silme sonrasında eski ekran/dosya erişimi. E-posta doğrulama ve şifre sıfırlama teslimi staging mail hesabında doğrulanmalı.
5. **Gemini sözleşmesi / maliyet:** Ücretsiz stub ile çift tıklama, foreground/background, ağ kaybı, timeout, tekrar ekran açma ve report regeneration senaryolarında POST sayısını kaydedin. `NEEDS_MORE_PHOTOS`, INCONCLUSIVE, FAILED, PROCESSING ve completed-with-report durumlarını doğrulayın. Canlı model kalite ve gerçek ücret ölçümü ayrı bütçe/onay gerektirir; burada geçti sayılmadı.
6. **FCM/APNs:** Android 13+ izin kabul/ret, token rotation, foreground/background/cold start. A logout → B login sırasında A bildirimi B'de görünmemeli. Backend veya Firebase tek tek çevrimdışıyken ve ikisi birden erişilemezken logout deneyin; 5 saniye içinde yerel çıkış tamamlanmalı. Remote token iptali tamamen offline durumda garanti edilemez; hassas notification payload politikası ve sunucu tarafı eski cihaz kaydı bu kabulde değerlendirilmelidir.
7. **Native ve dosyalar:** Fiziksel düşük bellekli ARM64 cihazda büyük JPEG/PNG/WebP, EXIF yönleri, bozuk/animasyonlu/HEIC seçim, kamera/galeri izin reddi; yüklemede ekran kapatma/hesap değiştirme. Türkçe uzun PDF, bozuk hash, finalize sonrası salt okunurluk ve native paylaşım. Dosya sınırını aşan içerik reddedilmeli, eski hesabın dosyası geri açılmamalı. Release profillemede peak heap, OOM ve UI gecikmesini ölçün.
8. **Play ve iOS:** Play tarafından dağıtılan test build'inde Standard Integrity ve immediate update/cancel/resume/store fallback deneyin; ADB yüklemesi kanıt değildir. iOS hedefleniyorsa macOS/Xcode ile native derleme, kamera/codec, APNs, Google, StoreKit, Maps, STT, paylaşım ve VoiceOver testleri gerekir.
9. **CI ve son karar:** Branch'i inceleyip PR kontrollerinin gerçek runner'da çalışmasını sağlayın. Disposable PostgreSQL / Docker ile atlanan persistence/concurrency testlerini mevcut backend workflow'unda çalıştırın. Güncel audit ve süreli istisnayı yeniden değerlendirin. Bu kapılar tamamlanmadan production build korumasını kaldırmayın.

### Yeniden çalıştırma

Node 24.21.0 ve README'deki Android JDK/SDK ortamını kullanın. Mevcut bağımlılıklar yoksa önce `mobile-rn` içinde `npm ci` çalıştırın.

```text
cd mobile-rn
npm run typecheck
npm run lint
npm test -- --ci
npm run test:ci-scripts
npx expo install --check
npm run check:config
npm run audit:ci
npx expo export --platform android --platform ios --source-maps --output-dir dist
node scripts/check-runtime-bundle.mjs dist
npx expo prebuild --platform android --no-install
cd android
gradlew.bat :app:assembleDebug :app:lintDebug -PreactNativeArchitectures=x86_64 --max-workers=2 --no-daemon
cd ..
node scripts/check-android-manifest.mjs
```

Android SDK cache erişimi veya registry ağ kısıtı varsa başarısız kontrolü başarılı saymayın. Audit JSON yerelde `mobile-rn/coverage/npm-audit.json`; Android log'u bu çalışmada `mobile-rn/.expo/audit-android-build-final.log`; bu çıktılar git dışında kalır. Güncel RN tekrar komutları `mobile-rn` içinde `npm run typecheck`, `npm run lint`, `npm test -- --ci`, `npm run test:ci-scripts` ve `npm run audit:ci`; backend/AI komutları `mvnw.cmd -B "-Dtest=*Test,*IT" test` ve `ai-service` içinde `python -m unittest discover -s tests -q`.

FastAPI'nin isteğe bağlı native görsel sözleşme testi için React Native hazırlayıcısının ürettiği `detail.jpg` ve `overview.jpg` dosyalarının dizinini `MOBILE_IMAGE_CONTRACT_DIR` ile verin. 48 MP reddetme fixture'ı artık `ai-service/tests/fixtures/` içindedir; normal AI testleri Flutter gerektirmez. Önceki `FLUTTER_IMAGE_CONTRACT_DIR` sonucu yukarıda tarihsel olarak korunur. Bu testte de Gemini provider mock'tur.

<a id="dependency-security-2026-11-30"></a>

## 30 Kasım 2026 — bağımlılık güvenliği düzeltmesi

Başlangıç `origin/master`: `e331fc7407d7edb44cf0b9dc0112ee8f0ee48064`
(PR #57 normal merge). Branch: `fix/dependency-security`. Önce bu commit'in
Maven runtime envanteri ve mevcut npm lockfile'ı yeniden tarandı. OSV: **222
paket, 0 sorgu hatası, 3 pakette 20 advisory**. npm: **33 moderate, 2 high**;
süresi dolan istisna nedeniyle mevcut gate high bulgularını reddetti. Bunlar
birbirinden bağımsız 35 advisory değildir; npm transitif etkilenen paketleri de sayar.

| Bulgu | Doğrulanan zincir | Uygulanan sürüm / durum | Uyumluluk yaklaşımı |
| --- | --- | --- | --- |
| [Guava / GHSA-xxph-c9ww-hj94](https://github.com/advisories/GHSA-xxph-c9ww-hj94) | `google-api-client:2.8.1 → guava:33.1.0-jre`; diğer Google istemcilerinin istekleri Maven mediation ile bu sürüme düşüyordu. | `33.7.2-jre`; ilk düzeltilmiş JRE sürümü. Güncel OSV sorgusunda bulgu yok. | Direct Google SDK ve Spring Boot sürümleri korunur. `dependencyManagement` bütün Guava yollarını aynı 33.x JRE sürümünde toplar; `failureaccess` da bağımlılığın gerektirdiği 1.0.3'e geçer. |
| [OpenTelemetry / GHSA-ccrj-gw8r-854m](https://github.com/advisories/GHSA-ccrj-gw8r-854m) | `firebase-admin:9.10.0 → google-cloud-storage:2.68.0 → opentelemetry-api/sdk`; talep edilen 1.57.0, Boot BOM tarafından 1.62.0'a yönetiliyordu. | BOM `1.67.0`; API/context/common/SDK modülleri birlikte hizalandı. Güncel OSV sorgusunda bulgu yok. | Spring Boot **4.1.0** ve Google SDK'ları değiştirilmez. Tek API JAR'ını farklı sürümde bırakmak yerine mevcut Boot property mekanizması kullanılır. |
| pypdf — 18 advisory | `requirements.txt → requirements-runtime.txt → pypdf==6.19.0`; başka bir paketin getirdiği transitif bağımlılık değildir. | `6.21.4`; önceki 18 kaydın fixed sınırlarının en büyüğü, aynı 6.x serisinde. Güncel OSV sorgusunda bulgu yok. | Production pin'i ve AI CI pin'i birlikte güncellenir. Gerçek iki sayfalı PDF ile başlık, metin ve sayfa işaretleri ingestion regresyonu eklendi. |
| [Zod / GHSA-mrhx-c7xc-m3w5](https://github.com/advisories/GHSA-mrhx-c7xc-m3w5), CLI'ye yayılan 2 high | Önce `expo:58.0.21 → @expo/cli:58.1.17 → zod:3.25.76`. Ayrıca `eslint-config-expo:58.0.4 → eslint-plugin-react-hooks:7.1.1 → zod`. | Mevcut semver aralığında CLI `58.1.22`; upstream CLI artık doğrudan Zod 3 kullanmıyor. Kalan ESLint zinciri, desteklediği `^3.25.0 || ^4.0.0` aralığında `zod:4.6.7` çözümler. İki high da yok. | Expo **58.0.21**, RN **0.88.1**, React **19.3.0** korunur. Uyumsuz Zod major override'ı uygulanmaz. |
| [glob / GHSA-3g3m-2fjr-6pw4](https://github.com/advisories/GHSA-3g3m-2fjr-6pw4) | `expo → @expo/fingerprint → glob:13.0.6`; `jest:30.5.2 → @jest/core/reporters/… → glob:10.5.0`. | Etkilenen `>=9.0.0 <=14.0.1` aralığına dar override: `14.0.2`, ilk fixed sürüm. | Jest/Expo için framework downgrade veya `audit fix --force` kullanılmaz. Bu transitif major geçişinde CLI/config, lint, Jest, fingerprint/OTA scriptleri ve iki platform export'u doğrulama kapsamıdır. |
| [minimatch / GHSA-g3hv-75wg-m249](https://github.com/advisories/GHSA-g3hv-75wg-m249) | `glob → minimatch`; ayrıca `eslint-config-expo → @typescript-eslint/typescript-estree → minimatch:10.2.6` ve `@expo/fingerprint → minimatch:10.2.6`. | Etkilenen `>=7.0.0 <11.0.1` aralığına dar override: `11.0.1`, ilk fixed sürüm. | Etkilenmeyen legacy `glob:7.2.3` / `minimatch:3.1.5` API'ları zorla değiştirilmez. Yeni sürümlerin Node gereksinimleri mevcut `.nvmrc` **24.21.0** ile uyumludur. |
| node-forge — 4 moderate advisory | `@expo/cli → node-forge`; `expo-updates → @expo/code-signing-certificates → node-forge`. | Mevcut `^1.4.0` aralığında `1.4.2 → 1.4.4`; npm bulguları yok. | Doğrudan framework ve imzalama akışı değiştirilmez; mevcut export/config ve yayın yapmayan OTA testleri korunur. |

pypdf fixed sınırları: `GHSA-39mj-jf6j-2qj3`, `GHSA-7mh2-4gg2-979f`
→ 6.20.0; `GHSA-9mx8-4j7g-633p`, `GHSA-qfv9-64jg-mh7p` → 6.20.1;
`GHSA-6vvc-x485-93v7`, `GHSA-cgf9-327m-v77c`, `GHSA-f54x-cmq8-qg57`
→ 6.21.0; `GHSA-5hx5-vpf9-5wcv` → 6.21.1;
`GHSA-6c7f-9265-g8fw`, `GHSA-gmh7-3g9r-mjh5`, `GHSA-jr96-gvgh-j3r4`
→ 6.21.2; `GHSA-42gh-23hr-vphw`, `GHSA-4vqv-7265-gm2w`,
`GHSA-62m5-6wh8-28x7`, `GHSA-x3rh-gjgm-fmqc` → 6.21.3;
`GHSA-5849-834g-hvw5`, `GHSA-cggf-277g-3q54`, `GHSA-mfr5-77xh-9j7h`
→ 6.21.4. [Upstream 6.21.4 release](https://github.com/py-pdf/pypdf/releases/tag/6.21.4).
node-forge kayıtları: [Ed25519](https://github.com/advisories/GHSA-6889-vf6x-f3g5),
[TLS compression](https://github.com/advisories/GHSA-w4xr-hqv8-ch44),
[HTTP trimming](https://github.com/advisories/GHSA-6cv4-p8m7-4r25),
[TLS session](https://github.com/advisories/GHSA-j8rw-jp99-435v).

Son taramalar: **OSV 222 paket / 0 hata / 0 advisory; npm tüm seviyelerde 0
bulgu / accepted=[]**. Kapsam Java'nın çözümlenmiş runtime bağımlılıkları,
Python requirements pin'leri ve npm lockfile'daki runtime/dev paketleridir;
Python'ın pinlenmemiş bütün transitif paketlerini taradığı iddia edilmez.
OSV sorgularında yalnızca paket adı/sürümü gönderildi. Raporlar yerelde ignored
`target/dependency-security-{before,after}-{osv,npm}.json` altında tutulur.

`package-lock.json` npm ile yeniden üretildi ve temiz `npm ci --ignore-scripts`
kurulumu geçti. Süresi dolan high tooling istisnası tamamen kaldırıldı;
geçmiş tarih verilse dahi high/critical bulguları reddeden regresyon korundu.
OSV gate'i, registry erişim/yanıt doğrulaması ve runtime source-map güvenlik
kontrolü kapatılmadı. Migration, ödeme/kredi kodu ve canlı konfigürasyon değişmedi.
Production DB, gerçek ödeme, deploy veya merge yapılmadı.

Yerel doğrulama (düzeltilmiş bağımlılıklarla):

- Backend/gerçek PostgreSQL: **450 test, 0 failure/error, 2 skip**. Docker olmayan
  yerelde mevcut `AiAssistantBusinessConcurrencyIT` ve
  `AiAssistantServiceConcurrencyIT` atlandı; ayrı PostgreSQL kredi/security
  testleri çalıştırıldı. Startup/Flyway smoke kontrolü CI'da ayrıca yürütülür.
- AI: **70 test, 69 geçti, 1 skip**. `MOBILE_IMAGE_CONTRACT_DIR` ile native
  hazırlanmış görseller gerektiren mevcut optional contract testi atlandı;
  yeni gerçek PDF ingestion regresyonu geçti. `pip check`: çakışma yok.
- Mobil: TypeScript, ESLint (`--max-warnings=0`), **138 Jest testi** ve
  **55 CI script testi** geçti. Expo SDK bundled-version uyumu ve development
  identity/permissions/production-secret guard kontrolleri geçti.
- Android **ve** iOS Hermes export: geçti; her kaynak haritasında **2136 kaynak**
  runtime gate'inden geçti. Bu JS/Hermes export sonucudur; fiziksel cihaz veya
  iOS Xcode native build sonucu değildir. Export yalnızca development kimliği,
  dotenv kapalı ve localhost API adresiyle üretildi; publish yapılmadı.
- OSV inventory/failure-handling script testleri **5/5** geçti. Güvenlik
  taramalarının 0 sonucu registry/OSV erişimiyle alındı, ağ hatası temiz sonuç
  olarak sunulmadı. Ayrıntılı GitHub sonuçları PR açıklamasında tutulur.
- Yayın yapmayan gerçek EAS CLI fixture'ları **10/10** geçti; upload, staging
  veya production publish komutu çalıştırılmadı.

### PR #58 — Android CI bellek düzeltmesi

Karşılaştırma: [31 Ekim başarılı koşu](https://github.com/GorkemErtas/ekspersiz/actions/runs/41213028502)
ve [43ae253 başarısız koşu](https://github.com/GorkemErtas/ekspersiz/actions/runs/46377449008).
Önceki başarılı debug/release logları Gradle 9.4.1, **2 GiB heap / 512 MiB
metaspace**, CLI `--max-workers=2 --no-daemon` gösterir. İki build de metaspace
baskısı uyarısı vermiştir. Bu koşulda henüz özel CI heap override adımı yoktu.

Başarısız koşu 6 GiB / 2 GiB yazmayı amaçlıyor; ancak gerçek properties çıktısında
`org.gradle.jvmargs` **yok**, yalnızca workers/parallel var. Expo properties
writer'ı son newline'ı garanti etmez. Üretilmiş dosya `hermesEnabled=true` ile
newline olmadan bittiğinde `cat >>` ilk JVM ayarını aynı satıra yapıştırır.
Önceki heap satırı `sed` ile silindiği için amaçlanan heap uygulanmaz. Gradle'ın
varsayılan heap'i 512 MiB'dir; eski log gerçek JVM heap'ini ölçmediğinden bu değer
başarısız koşuda doğrudan ölçülmüş sonuç diye sunulmaz. Ayrıca CLI worker=2,
dosyadaki worker=1'i eziyordu. Gerçek Java Properties okuyuculu regresyon EOF,
duplicate key ve önemli native özelliklerin korunmasını doğrular.

Dependency etkisi: başarılı baseline ile PR #58 arasında Expo 58.0.21,
React Native 0.88.1, Reanimated 4.7.1, Worklets 0.13.0 ve RN Gradle plugin
0.88.1 sürüm/integrity değerleri aynıdır. CLI/config/prebuild araçları güvenlik
patch'leriyle değişmiştir; bunların heap maliyetini artırdığını gösteren bir
ölçüm yoktur. Guava/OpenTelemetry/pypdf Android Gradle runtime bağımlılığı
değildir. Kanıtlanan sorun CI properties yazımı ve çelişen worker ayarıdır;
dependency sürümleri geri alınmadı.

Yeni CI profili:

| Koşul | Gradle heap / metaspace | Kotlin | Node | Gradle workers |
| --- | --- | --- | --- | --- |
| Etkin RAM ≥12 GiB (mevcut runner logu yaklaşık 15 GiB RAM, 14 GiB available) | 4 GiB / 1 GiB | in-process; daemon fallback 1.5 GiB / 512 MiB | 2 GiB | 1, parallel=false |
| Etkin RAM 7–12 GiB | 2 GiB / 768 MiB | in-process; fallback 1 GiB / 384 MiB | 1 GiB | 1, parallel=false |

Host RAM ve görünür cgroup sınırının küçüğü kullanılır, swap RAM sayılmaz.
7 GiB altı runner açık hata ile reddedilir. Büyük runner'da nominal heap 6'dan
4 GiB'e düşürülmüş, yardımcı süreçlere/OS/native compiler'a alan bırakılmıştır.
Kotlin'in Gradle heap'ini başka daemon'lara kontrolsüz kopyalaması engellenir.
`--no-daemon` persistent daemon bırakmaz; JVM argümanları için Gradle'ın tek
kullanımlık build JVM'i açması normaldir. Yeni init script gerçek build JVM'inde
heap ve worker/parallel değerlerini kontrol eder; sessizce yanlış bütçeyle
derlemeye devam etmez. Build wrapper kernel OOM-kill veya Gradle başarısızlığını
başarıya çeviremez.

Beş saniyede bir toplam process RSS tepe değeri, minimum MemAvailable ve cgroup
OOM-kill farkı ölçülür; sonuç `release-artifacts/android-memory/build.json`
olarak CI artifact'ına eklenir. RSS toplamı shared page'leri çift sayabileceği
için konservatif bir gözlemdir, unique memory değildir. Komut satırları/env veya
heap dump yüklenmez. Debug ARM64 APK/lint ve optimized x86_64 release
APK/AAB/lint ayrı matrix job'larında doğrulanır. Manifest/izinler, R8/Hermes,
AAB imzası, 16 KiB alignment ve üç emulator cold start kontrolü korunmuştur.
Gerçek native sonuçlar PR Checks ve açıklamasında raporlanır; yalnızca export
başarısı native build başarısı sayılmaz.

Referanslar: [Gradle JVM memory](https://docs.gradle.org/current/userguide/config_gradle.html),
[Kotlin daemon inheritance](https://kotlinlang.org/docs/gradle-compilation-and-caches.html),
[GitHub runner RAM](https://docs.github.com/en/actions/reference/runners/github-hosted-runners).
