# Kredi sistemi ve mağaza geçişi

## Fiyatlandırma

Referans para birimi TRY. Tek analiz 39,99 TL, tek asistan yanıtı 9,99 TL,
kalıcı ek araç slotu 4,99 TL. Kullanıcının son fiyat isteği, ilk taslaktaki
paket fiyatlarının yerine uygulanır: 5 adette %5, 10 adette %10, 20 adette %20.
50 adet için %25 kullanıldı; bu oran eski taslaktaki yaklaşık indirimi korur.
Fiyat önce toplam üzerinden hesaplanır ve kuruşa HALF_UP yuvarlanır.
Birim fiyatı, yuvarlanmış toplam / adet olarak gösterilir.

| Adet | İndirim | Analiz toplam | Analiz birim | Analiz tasarruf | Asistan toplam | Asistan birim | Asistan tasarruf |
|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | %0 | 39,99 | 39,99 | 0,00 | 9,99 | 9,99 | 0,00 |
| 5 | %5 | 189,95 | 37,99 | 10,00 | 47,45 | 9,49 | 2,50 |
| 10 | %10 | 359,91 | 35,99 | 39,99 | 89,91 | 8,99 | 9,99 |
| 20 | %20 | 639,84 | 31,99 | 159,96 | 159,84 | 7,99 | 39,96 |
| 50 | %25 | 1.499,63 | 29,99 | 499,87 | 374,63 | 7,49 | 124,87 |

Backend fiyatları referanstır. Mobil istemci tahsilat fiyatını RevenueCat StoreProduct
üzerinden alır. Tasarruf, aynı para birimindeki gerçek paket ve tekli ürün
fiyatlarından hesaplanır. Eksik/farklı para birimli ürünlerde tasarruf gösterilmez.
Mağazada olmayan ürünün referans fiyatı etiketlenir ve satın alma kapalıdır.

## Ürünler ve canlı mağaza ayarları

Merkezi katalog: `service/billing/CreditCatalog.java`.

| Tür | Ürün ID / RevenueCat package ID |
|---|---|
| Analiz | `eksper_analysis_{1,5,10,20,50}` |
| Asistan | `eksper_assistant_{1,5,10,20,50}` |
| Kalıcı slot | `eksper_slot_1` |

Toplam **11 tekrar satın alınabilir consumable** ürün vardır. Google
Play Console'da TRY fiyatlarını yukarıdaki tabloya göre yapılandırın. RevenueCat
`credits_v1` offering içindeki custom package ID, consumable store product ID ile
aynı olmalıdır. React Native istemcisi `credits_v1` offering'ini doğrudan okur;
mevcut canlı sürüm için RevenueCat current/default offering'ini geçiş sırasında
değiştirmeyin. Consumable ürünlere kalıcı subscription entitlement bağlamayın.

### Google Play Console 2026 — yeni tek seferlik ürün oluşturma

1. Play Console > Ekspersiz > **Google Play ile para kazanın > Ürünler > Tek seferlik ürünler** > **Tek seferlik ürün oluştur**.
2. `Ürün kimliği` olarak tabloda yer alan **tam SKU** girilir (ör. `eksper_analysis_1`). Ad: `1 AI Hasar Analizi Kredisi`. Açıklama: `Ekspersiz'de 1 adet AI hasar analizi için kullanılabilen süresiz kredi.`
3. Vergi ve uygunluk bilgilerinin uygulamanın gerçek niteliğine göre yapılandırılması gerekir.
4. **Satın alma seçeneği** oluştururken örnek seçenek kimliği `buy`; satın alma türü **Satın alma (Buy)** olmalı, **Kiralama (Rent)** seçilmemeli. Tekli SKU zaten adet kadar kredi verir: "Miktarlar ve sınırlar" üzerinden ayrıca çoklu adet satışı açılmaz.
5. Bölge Türkiye, para birimi TRY; ürünün tablodaki ilgili **toplam fiyatı** girilir. Fiyatı ve bölgesel kullanılabilirliği gözden geçirip satın alma seçeneğini etkinleştirin.
6. RevenueCat ürün kataloğuna **store product ID** üzerinden içeri aktarın; `credits_v1` offering'ine **custom package ID = aynı tam SKU** olacak şekilde ekleyin. Tüketilebilir paketlere subscription/lifetime entitlement bağlamayın.
7. Bütün SKU'lar hazır olsa bile gerçek kullanıcıların yeni satın alma ekranına ulaşabilmesi için güncel backend, webhook ve mobil sürümün birlikte doğrulanması gerekir; ürünleri kurmak tek başına krediyi teslim etmez.

Yeni modelde **ürün kimliği**, **satın alma seçeneği kimliği** ve **RevenueCat package kimliği** ayrı kavramlardır; uygulamanın beklediği ilk ve üçüncü kimlik yukarıdaki SKU'dur.

RevenueCat custom App User ID backend'in kalıcı `billing_customer_id` UUID'sidir;
e-posta veya cihaz ID'si değildir. Restore davranışını **Keep with original App
User ID** olarak ayarlayın.
Satın alma öncesi backend 30 günlük hesap bağlama kaydı açar. Gecikmiş Play ödemeleri bu kayıtla eşleştirilir.
Doğrulanmış satın alma zamanının bu pencereye düşmesi gerekir; pencere dışında
kalan/geçmiş niyeti bulunmayan alımlar otomatik kredi üretmez ve destek incelemesi
gerektirir. Bekleyen ödemenin kaç gün sonra tamamlandığını ve provider purchase
timestamp davranışını lisans test hesabıyla doğrulayın.

Sunucu ortamı: mevcut `REVENUECAT_SECRET_API_KEY`, `REVENUECAT_WEBHOOK_AUTHORIZATION`
ve varsa webhook imza ayarı. Mobil derlemede `EXPO_PUBLIC_REVENUECAT_ANDROID_PUBLIC_KEY`
veya `EXPO_PUBLIC_REVENUECAT_IOS_PUBLIC_KEY` kullanılır. Gizli anahtarlar sunucuda kalır.
Yalnızca izin listesindeki kişisel sandbox kredi alımları desteklenir.
[Sandbox kredi testleri](SANDBOX_CREDIT_PURCHASES.md).

Webhook `NON_RENEWING_PURCHASE` ve `CANCELLATION` kayıtları doğrulanmış exact
`app_user_id` için işlenir; alias listesindeki her hesaba kredi verilmez.
Store transaction ID her ortam içinde global tektir; V16 sandbox/production
kayıtlarını ayırır, ortamı bilinmeyen eski kayıtları LEGACY olarak korur. Reconciliation `store_transaction_id`
kullanır; RevenueCat'in dahili `id` alanını store transaction diye yorumlamaz.
Restore yeni hak üretmez. Refund önce gelse de tombstone tutulur. Harcanmış
kredinin iadesinde borç ayrı izlenir, kullanılabilir bakiye negatif gösterilmez.
İade/chargeback takibi için Play server notifications ve RevenueCat webhook
bağlantısını etkinleştirin. HTTP başarılı ama henüz doğrulanmamış ödeme için
uygulama başarı mesajı yerine bekleme mesajı gösterir; yeniden açılışta sync olur.

## Tüketim ve veri bütünlüğü

Her kullanıcı için `credit_accounts` içinde tek bir `user:{id}` anahtarı vardır.
Her hesabın bir araç slotu vardır. Ek slotlar, analiz ve asistan kredileri kalıcıdır.
Kullanılabilir bakiye, kalıcı kredilerden iade borcu düşüldükten sonra sıfırın altına inmez.
`credit_wallets` her kaynak için kalıcı kredi ve iade borcu bakiyelerini tutar.
Satın alma niyeti, doğrulanmış müşteri, ürün ve işlem kimliğiyle eşleştirilir.
İade özgün işlemin hesabına uygulanır. Tekrar gönderilen bildirimler yeni hak vermez.
V24 için [geçiş planını](CREDIT_ONLY_ROLLOUT.md) izleyin.

`CreditWalletService` kısa transaction içinde hesap satırını kilitler. Aynı
kullanıcının eşzamanlı pahalı istekleri advisory lock + aktif rezervasyonla
sınırlanır. Kilit beklemesi 3 saniyedir; meşgul isteği kontrollü hata alır.
Araç kapasitesi doğrulaması, aracın insert edildiği transaction'a katılır.
AI/network çağrıları kredi transaction'ı dışında yürür.

Analiz: önce 1 kredi rezerve edilir, Gemini görsel değerlendirmesi ve rapor tamamlanınca
rapor erişimi ile tüketim aynı transaction'da kaydedilir. Teknik hata veya
uygunsuz fotoğraf krediyi iade eder. Görsel analiz başarılı, rapor başarısızsa tekrar rapor
istenebilir; sadece başarılı tamamlanış ücretlenir. Önceden açılmış rapor tekrar
ücretlenmez. Asistan: request UUID + soru/araç/geçmiş hash'i, başarılı yanıtla
birlikte saklanır; aynı istek kayıtlı yanıtı döndürür. Kapsam dışı, açıklama
isteyen, yetersiz kanıtlı veya teknik hatalı yanıt rezervasyonu bırakır.

Rezervasyon 10 dakika geçerlidir. Her hesap işleminde süresi dolan rezervasyonlar
serbest bırakılır; cron veya Railway uyanıklığı gerekmez. Eski worker'ın geç
tamamlaması token ve rapor deneme kimliğiyle engellenir.

## Başlangıç kredileri ve cihaz doğrulaması

E-posta girişi ve Google girişi aynı claim servisine ulaşır. Başlangıç kredileri
yalnızca Play Integrity doğrulandıktan sonra bir kez 1 analiz + 2 asistan olarak
verilir. Eksik yapılandırma, emülatör veya doğrulama kesintisinde ücretsiz hak
verilmez; giriş ve ücretli krediler kullanılabilir. Merkezde yeniden kontrol
aksiyonu vardır. Hata durumunda verilmemiş krediler verilmiş gibi gösterilmez.

Sunucu ayarları:

- `CREDIT_DEVICE_HMAC_KEY`: en az 32 karakterlik yüksek entropili kalıcı secret.
- `PLAY_INTEGRITY_PACKAGE`: varsayılan `com.gorkem.ekspersiz`.
- `PLAY_INTEGRITY_CERTIFICATE_SHA256`: Play App Signing sertifikasının base64url SHA-256 özeti.
- `PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER`: Play uygulamasına bağlı Cloud project number.
- Railway için `PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON_B64`: Play Integrity token decode yetkisi verilmiş servis hesabının JSON dosyasının **tek satırlık Base64** kodlanmış içeriği. Bu secret'ı yalnızca backend service variables içinde saklayın; mobil uygulamaya, GitHub'a veya loglara koymayın. Alternatif olarak `GOOGLE_APPLICATION_CREDENTIALS` ile JSON dosya yolu veya desteklenen Google ADC iş yükü kimliği kullanılabilir. `FIREBASE_CREDENTIALS_JSON` değişkeninin varlığı bu entegrasyon için otomatik kimlik doğrulaması sağlamaz. Google Cloud projesinde API etkin, servis hesabı uygun yetkili ve Play Console bağlantısı tamamlanmış olmalıdır.

Native Android köprüsü Android ID'yi ve Standard Integrity token'ını sağlar.
Backend 3 dakikalık tek kullanımlık challenge, request hash, paket, imza,
`PLAY_RECOGNIZED`, `LICENSED`, `MEETS_DEVICE_INTEGRITY` ve zamanı denetler.
Ham cihaz ID'si/token saklanmaz; cihaz ve normalize hesap kimliği ayrı prefix'li
HMAC olarak tutulur. Claim device/account/identity benzersizlikleri PostgreSQL'de
atomiktir. Hesap silinince bu minimum tekrar kullanım kayıtları ve satın alma
tombstone'ları korunur; cached asistan yanıtı ve istek metadata'sı silinir.

**Mutlak fiziksel cihaz tekilliği garanti edilmez.** Android ID imza, kullanıcı
profili ve cihaz kapsamındadır; fabrika ayarı, farklı OS profili veya ele geçirilmiş
ortam sınırlardır. Integrity token, Android ID'nin donanımsal attestation'ı değildir;
request binding tek başına bu sınırı kaldırmaz. Device Recall erişimi projede
doğrulanamadığından kullanılmadı. Recall beta/erişim onayı alındığında eklenebilir.
İkinci el cihaz veya ortak cihaz daha önce hak kullanılmış görünebilir; otomatik
kimlik silme/reset yerine kayıt bazlı destek incelemesi yapılmalıdır. HMAC secret
rotasyonu önceki claim'leri geçersizleştirir: geçmiş anahtarlarla geçiş tasarlamadan
değiştirmeyin. Saklama süresi, açıklama metni ve KVKK dayanağı ürünün veri sorumlusu
tarafından belirlenmelidir; bu teknik uygulama hukuki uygunluk onayı değildir.

## Uzlaştırma

Doğrulanmış webhook ve sunucu tarafı RevenueCat sorgusu aynı işlem defterini kullanır. Güncel satın alma durumunu doğrulamak için gerekli RevenueCat V2 proje kimliği ve sunucu anahtarı eksikse doğrulanamayan iade durumu korunur. REVENUECAT_PROJECT_ID ve REVENUECAT_V2_SECRET_API_KEY yalnızca backend ortamında tanımlanır. Sahibi veya mağaza kanıtı eksik kayıtlar için hak oluşturmayın. Operatör incelemesinde mevcut kayıtları sağlayıcı verileriyle karşılaştırın.

Planlı uzlaştırma üretim satın almalarını ve doğrulama bekleyen sinyalleri izler. Görevler kısa veritabanı işlemleri, sürüm kontrolü ve süreli kilit kullanır. Ağ çağrıları sırasında veritabanı kilidi tutulmaz. Bir mağaza sorgusu başarısızsa mevcut bakiye korunur. Geçiş, doğrulama ve geri dönüş adımları [V24 planında](CREDIT_ONLY_ROLLOUT.md) yer alır.

## Sağlayıcı belgeleri

- [Play Integrity kurulumu](https://developer.android.com/google/play/integrity/setup)
- [Standard requests](https://developer.android.com/google/play/integrity/standard)
- [Device Recall](https://developer.android.com/google/play/integrity/device-recall)
- [RevenueCat customer API](https://www.revenuecat.com/docs/api-v1/customers)
- [RevenueCat non-subscriptions](https://www.revenuecat.com/docs/platform-resources/non-subscriptions)
- [RevenueCat restore davranışı](https://www.revenuecat.com/docs/projects/restore-behavior)
