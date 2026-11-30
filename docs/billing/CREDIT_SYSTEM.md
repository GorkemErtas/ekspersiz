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

Business: **4.999,99 TL / ay**, şirket genelinde 10 aktif araç kapasitesi,
her gerçek abonelik döneminde 100 analiz + 200 asistan kredisi.
100 × 39,99 + 200 × 9,99 = 5.997,00 TL tekli kredi değeri;
Business farkı 997,01 TL (%16,63). Bu, **tekli alımlarla karşılaştırmadır**.
İndirimli 50'li paketlerle aynı kredi miktarı 4.497,78 TL olur; Business ayrıca
şirket yönetimini ve ortak araç kapasitesini içerir. En ucuz kredi paketi olduğu
iddia edilmez. Kalıcı slotların değeri her ay tekrar tasarruf olarak yazılmaz.

Backend fiyatları referanstır. Flutter tahsilat fiyatını RevenueCat StoreProduct
üzerinden alır. Tasarruf, aynı para birimindeki gerçek paket ve tekli ürün
fiyatlarından hesaplanır. Eksik/farklı para birimli ürünlerde tasarruf gösterilmez.
Mağazada olmayan ürünün referans fiyatı etiketlenir ve satın alma kapalıdır.

## Ürünler ve canlı mağaza ayarları

Merkezi katalog: `service/billing/CreditCatalog.java`.

| Tür | Kişisel ürün ID / RevenueCat package ID | Şirket ürün ID / package ID |
|---|---|---|
| Analiz | `eksper_analysis_{1,5,10,20,50}` | `eksper_analysis_{1,5,10,20,50}_business` |
| Asistan | `eksper_assistant_{1,5,10,20,50}` | `eksper_assistant_{1,5,10,20,50}_business` |
| Kalıcı slot | `eksper_slot_1` | `eksper_slot_1_business` |
| Business aboneliği | `eksper_business_monthly`, package `business_monthly` | Aynı mevcut ürün |

İlk üç satır toplam **22 tekrar satın alınabilir consumable** üründür. Google
Play Console'da TRY fiyatlarını yukarıdaki tabloya göre yapılandırın. RevenueCat
`credits_v1` offering içindeki custom package ID, consumable store product ID ile
aynı olmalıdır. Yeni Flutter sürümü `credits_v1` offering'ini doğrudan okur;
mevcut canlı sürüm için RevenueCat current/default offering'ini geçiş sırasında
değiştirmeyin. `credits_v1` içinde `business_monthly` paketi de bulunmalıdır. Consumable ürünlere kalıcı subscription entitlement bağlamayın.
Business mevcut aylık ürününde kalır; onaylanan aylık fiyatı **4.999,99 TL** olarak Play Console'da yapılandırılmalıdır. Kodda ve belgelerdeki bu rakam mağazadaki mevcut fiyatı kendiliğinden değiştirmez.

### Google Play Console 2026 — yeni tek seferlik ürün oluşturma

1. Play Console > Ekspersiz > **Google Play ile para kazanın > Ürünler > Tek seferlik ürünler** > **Tek seferlik ürün oluştur**.
2. `Ürün kimliği` olarak tabloda yer alan **tam SKU** girilir (ör. `eksper_analysis_1`). Ad: `1 AI Hasar Analizi Kredisi`. Açıklama: `Ekspersiz'de 1 adet AI hasar analizi için kullanılabilen süresiz kredi.`
3. Vergi ve uygunluk bilgilerinin uygulamanın gerçek niteliğine göre yapılandırılması gerekir.
4. **Satın alma seçeneği** oluştururken örnek seçenek kimliği `buy`; satın alma türü **Satın alma (Buy)** olmalı, **Kiralama (Rent)** seçilmemeli. Tekli SKU zaten adet kadar kredi verir: "Miktarlar ve sınırlar" üzerinden ayrıca çoklu adet satışı açılmaz.
5. Bölge Türkiye, para birimi TRY; ürünün tablodaki ilgili **toplam fiyatı** girilir. Fiyatı ve bölgesel kullanılabilirliği gözden geçirip satın alma seçeneğini etkinleştirin.
6. RevenueCat ürün kataloğuna **store product ID** üzerinden içeri aktarın; current offering'e **custom package ID = aynı tam SKU** olacak şekilde ekleyin. Tüketilebilir paketlere subscription/lifetime entitlement bağlamayın.
7. Bütün SKU'lar hazır olsa bile gerçek kullanıcıların yeni satın alma ekranına ulaşabilmesi için backend V14, webhook ve mobil sürümün birlikte doğrulanması gerekir; ürünleri kurmak tek başına krediyi teslim etmez.

Yeni modelde **ürün kimliği**, **satın alma seçeneği kimliği** ve **RevenueCat package kimliği** ayrı kavramlardır; uygulamanın beklediği ilk ve üçüncü kimlik yukarıdaki SKU'dur.

Mevcut aboneler için mağazanın fiyat değişikliği/onay sürecini ayrıca yönetin.

RevenueCat custom App User ID backend'in kalıcı `billing_customer_id` UUID'sidir;
e-posta veya cihaz ID'si değildir. Restore davranışını **Keep with original App
User ID** olarak ayarlayın. Şirket alımlarının ayrı SKU'ları, kişisel/şirket hedefi
karışmasını önler. Satın alma öncesi backend 30 günlük hesap bağlama kaydı açar. Bu süre, Google Play'de beklemeye alınan ve daha sonra kesinleşen satın alımların hak kaybı olmadan eşleştirilmesi içindir.
Doğrulanmış satın alma zamanının bu pencereye düşmesi gerekir; pencere dışında
kalan/geçmiş niyeti bulunmayan alımlar otomatik kredi üretmez ve destek incelemesi
gerektirir. Bekleyen ödemenin kaç gün sonra tamamlandığını ve provider purchase
timestamp davranışını lisans test hesabıyla doğrulayın.

Sunucu ortamı: mevcut `REVENUECAT_SECRET_API_KEY`, `REVENUECAT_WEBHOOK_AUTHORIZATION`
ve varsa webhook imza ayarı. Mobil derlemede `REVENUECAT_ANDROID_PUBLIC_KEY`.
Secret anahtarları Flutter'a koymayın. Satın alma kaynak ortamını kalıcı olarak
ayırın. Üretim backend'inde sunucu izin listesindeki kişisel sandbox kredi
testleri ve izole sandbox Business şirketleri desteklenir. Sandbox şirket
consumable alımları kapalıdır; Business test bütçesi yenilemeyle artmaz.
Kurulum: [Sandbox kredi testleri](SANDBOX_CREDIT_PURCHASES.md),
[Business test politikası](PRODUCTION_BUSINESS_SANDBOX.md).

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

`credit_accounts` kişisel ve şirket hesaplarını ayırır. Her resource için
`credit_wallets` kalıcı, dönemlik ve iade borcu tutar. Şirket havuzunu OWNER ve
MEMBER birlikte kullanır; yalnızca aktif Business sahibi şirket adına alabilir.
Üyelikten ayrılmak kişinin kişisel bakiyesini değiştirmez.

Yeni mobil istemci `X-Workspace: PERSONAL|BUSINESS` ile aktif alanı açıkça seçer.
Kredi ekranı aynı seçimi kullanır; yetersiz bakiyede diğer hesap devreye girmez.
Yeni isteklerde `/credits` yalnız seçili hesabın bakiyesini yükler; diğer hesap
alanı `null` olur. Header göndermeyen eski istemciye önceki iki hesaplı yanıt korunur.
Üye kendi kişisel alanında kişisel paket alabilir; şirket adına alım OWNER kuralındadır.

Satın alma niyetinin SKU/hesap türü açık workspace ile eşleşmelidir. Webhook,
pending purchase, refund ve uzlaştırma aktif mobil seçime göre yeniden yönlendirilmez;
kayıtlı işlem/niyet hesabını kullanır. Rezervasyon tamamlama kaynak hesabını ve güncel
şirket üyeliğini doğrular; üye çıkarılırsa tüketim reddedilir. İade, güncel seçime
bakmadan token'ın orijinal havuzuna yapılabilir. Mevcut dönem/iade/idempotency
kuralları korunur. [Mimari ve doğrulama](../architecture/PERSONAL_BUSINESS_WORKSPACES.md).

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
tamamlaması token ve rapor deneme kimliğiyle engellenir. Dönemlik iadeler sadece
aynı geçerli döneme döner. Dönem değişince yeni 100/200 bir defa tanımlanır;
kalan dönem kredileri devretmez. İptal, geçerli ödenmiş dönemi erken kapatmaz.
Business sona erince kalıcı şirket bakiyesi korunur ama şirket AI kullanımı ve
yeni şirket aracı ekleme aktif abonelik gerektirir.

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
- Railway için `PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON_B64`: Play Integrity token decode yetkisi verilmiş servis hesabının JSON dosyasının **tek satırlık Base64** kodlanmış içeriği. Bu secret'ı yalnızca backend service variables içinde saklayın; Flutter'a, GitHub'a veya loglara koymayın. Alternatif olarak `GOOGLE_APPLICATION_CREDENTIALS` ile JSON dosya yolu veya desteklenen Google ADC iş yükü kimliği kullanılabilir. `FIREBASE_CREDENTIALS_JSON` değişkeninin varlığı bu entegrasyon için otomatik kimlik doğrulaması sağlamaz. Google Cloud projesinde API etkin, servis hesabı uygun yetkili ve Play Console bağlantısı tamamlanmış olmalıdır.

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

## Migration ve yayın sırası

Yeni `V14__credit_wallets.sql`, V1–V13 dosyalarını değiştirmez. Eski satın alınmış
analiz bakiyesini ve transaction ID'lerini taşır; restore ile yeniden kazanç
engellenir. Mevcut araçları silmez; kapasite fazlasını kalıcı ek slot olarak korur.
Aktif PLUS/PRO kullanıcılarının kalan analiz ve ücretli dönem asistan hakları
bir defa aktarılır. Geçerli eski planların mağaza yenilemeleri de ödenmiş süre
boyunca desteklenir; katalogdan yeni PLUS/PRO satışı kaldırılmıştır. Store Console
ve RC offering'de yeni satışları kapatın, mevcut abonelikleri kullanıcıdan habersiz
iptal etmeyin. Yönet/iptal bağlantısı uygulamada korunur.

Mevcut Business analizlerinin geçerli ay kullanımı düşülür. Eski asistan günlük
kayıtları geçmiş şirket sahipliği taşımadığından yeni ortak asistan havuzu geçişte
200 ile açılır; sonraki dönemler gerçek abonelik başlangıç kimliğiyle yenilenir.
Önceki FREE aylık haklar yeniden üretilmez; mevcut hesapların başlangıç hakkı da
aynı güvenli cihaz claim'inden bir kere değerlendirilir.

1. Veritabanı yedeği alın; migration'ı üretim kopyasında ve gerçek pgvector ile deneyin.
2. Play/RevenueCat ürünlerini, offering'i, refund notifications ve Integrity ayarlarını hazırlayın.
3. Backend + V14'ü yayınlayın. Migration sonrası eski backend yazıcısını çalıştırmayın:
   eski ve yeni ledger arasında çift yazım yoktur. Rollback sadece şema geri almak
   değildir; bu sırada gelen satın alma/tüketimleri uzlaştırmak gerekir.
4. Flutter build **40** ve üzerini yayınlayın; ardından `MINIMUM_ANDROID_BUILD=40`
   ayarlayın. Eski client kredi kontrolünü backend'de atlayamaz, fakat yeni fiyat ve
   hata akışı için yükseltme gerekir. Bu değişken dağıtım ortamında ayrıca ayarlanır.
5. Lisans test kullanıcısıyla iki kez aynı consumable, pending, iptal, refund,
   restore, hesap değişimi, iki çalışan eşzamanlı kullanım ve gerçek cihaz claim'ini deneyin.

## V19 ve V20 kredi bütünlüğü geçişi

Bu geçiş normal bir rolling deployment olarak uygulanmamalıdır. Eski backend
hesap bazındaki `credit_wallets.periodic` alanını harcar; yeni backend ayrıca
global `credit_subscription_periods` sayacını harcar. Şema genişlemesinin eski
SQL'i çalıştırabilmesi, iki writer'ın finansal olarak uyumlu olduğu anlamına gelmez.
Eski sürümün yeni sayacı bilmeden yaptığı tüketim, global bütçeden düşmez.
V19'daki yerel bakiye snapshot'ından sonra eski tahsis/expiry yazıları da snapshot'ı
geçersizleştirebilir. Bu nedenle eski writer'lar **V19 başlamadan önce** durmalıdır.

### RevenueCat sözleşmesi ve eksik metadata

İstemci `GET /v1/subscribers/{app_user_id}` kullanır. 29 Kasım 2026'da incelenen
[resmi v1 OpenAPI sözleşmesi](https://www.revenuecat.com/docs/redocusaurus/openapi-v1-customer-info-model.yaml)
subscription `store_transaction_id` alanını tanımlar. Resmi
[Customer Info örnekleri](https://www.revenuecat.com/docs/api-v1/customer-info-model)
Google renewal Order ID'sini ve Apple transaction ID'sini içerir; Apple örneğinde
JSON sayı da kullanılır. İstemci sayı/string kimlikleri kayıpsız metne dönüştürür.
V1 şemasında bu alan için `required` garantisi yoktur. V1 yanıtında
`original_transaction_id` varlığına dayanılmaz; bu alan tek başına dönem kimliği sayılmaz.

Apple'ın [transactionId sözleşmesi](https://developer.apple.com/documentation/appstoreserverapi/transactionid)
ham işlem kimliğinin restore sırasında da değişebildiğini belirtir. Bu nedenle
tek başına yeni bir işlem kimliği yeni ücretli dönem kanıtı sayılmaz. Doğrulanmış
`INITIAL_PURCHASE`/`RENEWAL` webhook'larının abonelik kökü ve dönem eşlemesi,
API'nin doğruladığı işlem/ürün/tarih ile birleştirilir; aynı kök ve ücretli dönem
farklı Apple restore kimliklerinde aynı global bütçeyi kullanır. Yenilemenin
yeni dönem başlangıcı ayrı bütçedir. Apple'da kimlik değişmiş, kök kanıtı
eksikse mevcut dönemle çakışma açık uzlaştırma hatasıyla durur; yeni kota
üretilmez. V1'de her restore için bu kök metadata'sının geleceği varsayılmaz.
Bu uç durumda otomatik restore'un tamamlanması sağlayıcıdan doğrulanmış
webhook/export kimlik kanıtı gerektirebilir. Timestamp tek başına sahiplik veya
abonelik kökü ataması için kullanılmaz.

Seçilen production aboneliğinde doğrulanmış dönem/mağaza kimliği yoksa sync
`502` verir ve transaction geri alınır; müşteriye sessizce `VERIFIED` ve sıfır
kredi verilmez. Aynı ürün, mağaza, ortam ve başlangıç için önceden doğrulanmış
kimlik korunabilir. Mevcut yerel banka bakiyesi silinmez. Yeni dönem için kimlik
uydurulmaz: sağlayıcı metadata arızası çözülene kadar yeni tahsis bekleyebilir.

Consumable yanıtında `refunded_at` alanının yokluğu, açık `null` değerinden ayrı
tutulur. Eksik alan iadenin geri alındığını kanıtlamaz. Yerelde refunded olan
satın alım için tarihli v1 yanıtı açıkça unrefunded durumu bildirmiyorsa,
[v2 salt-okuma purchase araması](https://www.revenuecat.com/docs/api-v2/purchase)
manuel sync sırasında aynı mağaza işlem kimliği ve ortamında `owned` durumunu
doğrular. Webhook/TRANSFER işlemine ek v2 ağ çağrısı eklenmez. `refunded`,
kimlik/ortam uyuşmazlığı, belirsiz sonuç, eksik tarih veya yetki/sağlayıcı hatası
reversal kredisi oluşturmaz. Satın alma ilk sahibinde kalır. API isteği sürerken
kaydedilmiş daha yeni yerel refund, eski snapshot ile geri alınamaz. API gözlem
zamanı gerçek webhook olay sırasından ayrı saklanır; geç gelen gerçek refund'u
bastırmaz. Önceki API snapshot'ı yeni refund'u tekrar geri alamaz.

V2 fallback için operatörün gelecekte, ayrı yetkilendirilmiş kurulumda sağlaması
gereken backend değişkenleri `REVENUECAT_PROJECT_ID` ve
`REVENUECAT_V2_SECRET_API_KEY`'dir. Anahtar yalnızca
`customer_information:purchases:read` yetkisine ihtiyaç duyar. V1 anahtarı v2'de
kullanılmaz; [resmi v2 kimlik doğrulaması](https://www.revenuecat.com/docs/api-v2)
ayrı v2 anahtarı ister. Kod bu ayarlar yokken dış çağrı yapmaz; doğrulanamayan
reversal için `PURCHASE_RECONCILIATION_PENDING` bildirir ve kredi/borcu korur.
Bu durum doğrulanmış abonelik yenilemesini veya bağımsız yeni satın alımın
teslimini engellemez. API bu durumu mevcut string alanında bildirir; mevcut mobil
ödeme akışı tekrar ödeme açmaz ve teyitsiz reversal kredisi alamaz.
Bu görevde canlı değişken değerleri okunmadı ve yapılandırma değiştirilmedi.
Normal subscription/consumable akışı ve imzalı
webhook reversal'ı v2 kurulumuna bağımlı değildir.

### Cutover öncesi aktif müşteriler

V19 değiştirilmez. V20, o anda aktif production aboneliği olan yerel canonical
müşteri/plan/dönem için ilk tahsis hakkını snapshot'lar. Aynı dönem için wallet
başlangıcı veya eski tahsis ledger anahtarı varsa hak önceden verilmiş sayılır;
sıfır bakiye yeniden doldurulmaz. Hiç tahsis almamış aktif müşteri, aynı müşteri
ve dönem sunucudan doğrulandığında global bütçeyi bir kez açabilir. Business
müşterisinin şirketini cutover'dan sonra ilk kez oluşturması da desteklenir.
Sandbox üyeliği bağımsız bir ücretli kişisel hakkı silmez; sandbox abonelikleri
production snapshot'ına dahil edilmez.

Başka hesapta aynı başlangıca ait henüz receipt kimliğine bağlanmamış eski tahsis
kanıtı varsa ilk tam kota otomatik verilmez. Bu benzerlik sahiplik kanıtı sayılmaz;
müşterileri birleştirmek yerine açık uzlaştırma hatası üretilir. Doğrulanmış eski
kalan banka bağlanınca hedef hesap aynı global kalanı kullanır. Bu muhafazakâr
kontrol bağımsız iki satın alımın aynı başlangıç zamanına sahip olduğu durumlarda
da önce kanıtın tamamlanmasını gerektirebilir; bakiye ve borç değiştirilmez.

Önceden verilmiş yerel kredi ve tutulan rezervasyonlar bir kez global döneme
bağlanır. Başka hesaba restore aynı global kalanı görür. Önceki tüketimler,
kalıcı kredi ve borç korunur. Receipt sahibi veya tarihsel aktarım eşleşmesi
kanıttan çıkarılamıyorsa kullanıcılar tarih/ürün benzerliğine göre birleştirilmez.
Kaynağı doğrulanamayan eski transferler destek incelemesi/kanıtlı uzlaştırma
gerektirebilir; henüz claim edilmemiş kaynak hakkı başka bir kişiye tahminle verilmez.

### Railway için gözlenen durum

29 Kasım 2026 salt-okuma servis metadata'sı: backend kaynağı
`GorkemErtas/ekspersiz:master`, `checkSuites=false`, Railpack V3, tek SFO replica,
`sleepApplication=true` ve `/data/uploads` volume mount'u. Dönen deploy config'de
healthcheck ve özel overlap/drain ayarı yok. Değişken değerleri okunmadı.
V2 project/key değişken adları doğrudan servis değişken listesinde görünmedi;
shared/inherited yapılandırma bu gözlemle doğrulanmış sayılmaz.

[Railway healthcheck](https://docs.railway.com/deployments/healthchecks) trafiği
yeni sürüme geçirmeden hazır olmayı bekler; startup Flyway'ın eski writer
çalışırken başlamasını engelleyen DB bariyeri değildir. Aynı volume'a bağlı
deployments için platform eşzamanlı mount'u önlese de bu, diğer service/worker'ları
ve devam eden DB işlemlerini kapsayan bir finansal writer fence olarak kabul
edilmemelidir. Sadece overlap süresini sıfırlamak da bu bariyeri sağlamaz.
[Draining süresi](https://docs.railway.com/deployments/troubleshooting/slow-deployments)
ve tüm writer envanteri ayrıca doğrulanmalıdır.

### Güvenli deployment prosedürü

Aşağıdaki adımlar gelecekte yetkili operatör tarafından uygulanmalıdır; bu PR
incelemesinde hiçbir production adımı çalıştırılmadı.

1. **Merge öncesi kapı:** Railway master otomatik deploy tetikleyicisini operatör
   kontrolüne alın. `checkSuites=false` nedeniyle yeşil PR kontrollerinin otomatik
   bir yayın bariyeri olduğunu varsaymayın. Test edilmiş commit/image digest'ini
   sabitleyin. V2 fallback gerekiyorsa salt-okuma anahtarını güvenli kanaldan
   hazırlayın; anahtarı PR, komut çıktısı veya loga koymayın.
2. Ayrı bir staging DB'de anonimleştirilmiş temsili veriyle V18 → V19 → V20,
   aktif/ilk tahsissiz/harcanmış dönem, grace ve refund senaryolarını deneyin.
   Restore edilebilir yedek, retention ve point-in-time recovery durumunu
   doğrulayın; migration kilit süresini veri hacmine göre ölçün.
3. Bakım penceresi açın. Finansal istekleri ve webhook girişini geçici `503` ile
   durdurun; webhook'ları `200` ile düşürmeyin. Provider retry/replay planını ve
   belirsiz store işlemleri için yeniden sync yolunu hazırlayın. Eski backend'in
   bütün replica/region'larını, doğrudan/private girişlerini ve finansal DB
   yazabilen worker/cron'ları envanterden kontrol edin. Devam eden AI isteklerini
   tamamlatın veya lease/timeout prosedürüyle sonlandırın.
4. **Zorunlu bariyer:** Bütün eski writer process'lerini durdurun. Aktif eski
   deployment, açık eski app DB oturumu/transaction veya tekrar başlayabilecek
   otomatik job bulunmadığını platform envanteri ve DB oturum incelemesiyle
   doğrulayın. Tek başına trafiği kesmek, replica sayısı veya healthcheck yeterli
   kanıt değildir. Bu bariyer sağlanamıyorsa migration'ı başlatmayın.
5. Sabitlenmiş yeni image'i bakım penceresinde başlatın; Flyway V19/V20 çalışsın.
   V19 bir dosya olarak başarılı olduktan sonra V20 hatası V19'u geri almaz;
   Flyway her migration'ı ayrı transaction'da uygular. `flyway_schema_history`
   ve kolon/tablo doğrulamasında **iki sürümün de başarılı** olduğunu, yeni
   commit'in çalıştığını ve eski process'lerin kapalı kaldığını kontrol edin.
6. Bakım sürerken yeniden tahsis/borç/sahiplik değişikliği yaratmadan sayısal
   bakiye ve rezervasyon korunumunu inceleyin. Provider okuma yetkisini ve
   metadata tamlığını doğrulayın. Lisans/sandbox finansal senaryolarını production
   bakiyelerine dokunmadan izole ortamda çalıştırın. Ardından yalnızca yeni
   writer'larla trafiği açın; webhook replay ve kullanıcı sync işlemlerini
   idempotent akıştan yürütün. `502` doğrulama hatası, `PURCHASE_RECONCILIATION_PENDING`, unreconciled dönem,
   lock timeout ve tekrar eden webhook'ları izleyin; krediyi elle sıfırlamayın.

### Rollback ve ihlal durumunda kurtarma

- V19 başlamadan vazgeçilirse eski image normal şekilde kullanılabilir.
- V19 veya V20 uygulanmışsa **Railway'den eski image'e normal rollback yapmayın**.
  Schema ve ledger'ı koruyup V19/V20 uyumlu düzeltici image kullanın; bakım
  bariyerini kaldırmadan sorunu giderin. Şema silme, Flyway repair, bakiye reset
  veya eski credit_events replay'i kurtarma prosedürü değildir.
- [Railway rollback](https://docs.railway.com/deployments/deployment-actions)
  eski image ile özel değişkenleri de geri getirir. Eksik/eski v2 ayarını veya
  eski writer davranışını geri getirebilir; finansal veri tabanı zamanı geri alınmaz.
- Eski writer'ın V19 sonrası çalıştığı fark edilirse finansal trafiği yeniden
  durdurun. Geçiş snapshot'ını güvenilir varsaymayın. Zaman aralığı, ledger,
  rezervasyon, receipt ve webhook kanıtlarını koruyarak dönem bazında uzlaştırın;
  sahiplik tahmin etmeyin veya tam kota dağıtarak farkı kapatmayın.
- DB yedeğine dönüş son çaredir ve ayrı olay yönetimi/onay gerektirir. Store'da
  gerçekleşmiş ödemeler DB restore ile geri alınmaz; yedekten sonra gelen
  satın alma/refund/tüketimler korunup yeniden uzlaştırılmadan trafik açılmaz.

### Ayrı takip gerektiren mevcut mobil CI kusuru

PR #56'nın ilk mobil-runtime değişikliği koşumunda ana mobil kontroller ve
Android/iOS JS export geçti, fakat
[compatibility işi](https://github.com/GorkemErtas/ekspersiz/actions/runs/46287008525)
`Native fingerprint could not be determined` hatasıyla durdu. Fingerprint
uyuşmazlığı bulunmadı: workflow development/OTA-disabled config ile runtime
fingerprint resolver'ını çağırıyordu ve kullanılabilir runtime üretilemiyordu.
Güvenlik kontrolü doğru biçimde başarısız kaldı; gevşetilmedi veya atlatılmadı.

İsteğe bağlı UI kartı bu billing PR'ından çıkarıldı. Mobil runtime kaynakları
master ile aynıdır; yalnızca ödeme regresyon testi eklendi. Değişmeyen mevcut
classifier bu kapsamı `none` olarak belirler; fingerprint/native build/publish
işlerinin planlı atlanması, fingerprint doğrulaması geçti diye sunulmaz.
Gelecekteki UI/OTA PR'ı için CI'ya aynı sentetik, yayın yapmayan fingerprint
config'ini iki checkout'a da veren düzeltme ve gerçek karşılaştırma regresyonu
eklenmeli; placeholder hash, guard'ın kapatılması veya classifier gevşetmesi
kullanılmamalıdır. Bu görevde workflow, classifier ve fingerprint guard değişmedi.

## Yerel doğrulama

- `mvnw.cmd test`: backend unit/controller testleri.
- `mvnw.cmd test -Dcredit.test.jdbc-url=jdbc:postgresql://127.0.0.1:55439/credit_system_test`
  ayrı disposable PostgreSQL'de kredi migration/ledger/concurrency testlerini de çalıştırır.
  Varsayılan test kullanıcısı `credit_test`; şifre boş, yalnızca yerel test cluster'ı.
  Test kendi `credit_wallet_test` şemasını oluşturur ve kaldırır. V1–V14 uygulanır.
  Yerel Windows cluster'ında pgvector olmadığından sadece testte vector alanı
  REAL[] ile değiştirilir; üretim migration'ı değiştirilmez.
- `flutter test --no-pub`: 144 test; fiyat/tasarruf, eksik ürün, pending,
  kişisel/şirket görünümü, 320 px/2× metin ve dark/light dahil.
  Son şirket yönlendirmesi eklemesi sonrası satın alma ekranının 9 testi ayrıca geçti.
- `flutter analyze --no-pub` ve `flutter build apk --debug --no-pub`.

Canlı Play satın alımı, gerçek imzalı cihaz token'ı ve üretim migration'ı bu
çalışmada yürütülmedi. Mağaza fiyatları kod commit'i ile kendiliğinden değişmez.
Eski opt-in `InspectionPersistenceTest` ayrı `inspection.test.jdbc-url` gerektirir;
kredi testinin yerine geçmez ve bu doğrulama koşusunda etkinleştirilmedi.

## V21 — RevenueCat uzlaştırması (29 Kasım 2026)

Bu değişiklik production üzerinde çalıştırılmadı. Kullanıcının verdiği bilgiye göre
bugüne kadar gerçek ücretli abonelik/paket satışı yok ve mevcut kullanıcılar Free.
V1–V20 değişmez; V21 bakiye, borç, satın alma sahibi veya dönem tahsisini değiştirmez.
Yeni tablolar iş sırası/lease/hız sınırı içindir. Eski satın almaların mağaza ve tarih
metadata'sı tahmin edilmez; yalnızca doğrulanmış API/webhook verisiyle doldurulur.

Akış: kısa transaction içinde canonical kullanıcı + 90 saniyelik lease alınır;
RevenueCat V1/V2 çağrıları transaction ve finansal kilitler dışında yapılır; ikinci
kısa transaction kullanıcıyı tekrar yükleyip lease, revision, son provider snapshot
ve webhook zamanını denetler. Webhook sırasında gelen yeni bilgi eski fetch'i
geçersiz kılar. Finansal uygulama, dönem kimliği, ilk sahip, kredi/borç mahsuplaşması
ve ledger idempotency kontrollerini aynı transaction içinde korur. Transaction
içinden sync/webhook başlatılması reddedilir; HTTP katmanında da ayrı kontrol vardır.

Webhook önce olay kaydını ve yeniden deneme niyetini atomik kaydeder. Consumable
olayları aynı transaction içinde ledger'a uygulanır. Abonelik sinyalinin API
doğrulaması bundan sonra yapılır. Provider hatasında kayıtlı sinyal kaybolmaz;
webhook ACK'si aboneliğin o anda değiştiği anlamına gelmez. Geçersiz auth/payload
bu kabul yoluna giremez. API başarısızlığı veya tarihsiz/eski snapshot, geçerli
aboneliği iptal etmez ve mevcut finansal durumu değiştirmez.

Arka plan işi mevcut Spring scheduler altyapısında ayrı tek thread kullanır.
Varsayılan başlangıç/bekleme 60 saniye, batch en fazla 5 müşteri, batch için yeni
müşteri başlatma bütçesi 45 saniyedir; başlayan son bounded HTTP işlemi bunu
aşabilir. Aktif/yakın geçmişteki production abonelikleri ve production satın alma
kayıtları seçilir. Free kullanıcı tablosu taranmaz; başarısız Free manuel sync'i
kendiliğinden arka plan adayına dönüşmez. Sandbox sinyalleri manuel/webhook
doğrulamasını sürdürebilir, sandbox abonelik/paketleri periyodik production
aday listesine alınmaz. Mevcut allowlist ve canonical sahiplik kontrolleri korunur.

Abonelikler normalde 6 saatte bir, ücretli/grace sınırı yaklaşıyorsa sınırdan
yaklaşık 1 dakika sonra kontrol edilir (en az 5 dakika aralık). Süresi bitmiş
abonelikler dönem sonundan itibaren 30 gün, production webhook'la değişen
hesaplar sinyalden itibaren 30 gün izlenir. Bilinen production paketleri günlük
kontrol edilir; eksik V2 doğrulaması exponential backoff ile yeniden kontrol oluşturur.
Fetch başına en fazla 3 V2 satın alma sorgusu yapılır; deneme tarihi sıralaması
tek bir başarısız kaydın diğer kayıtları sürekli engellemesini önler.

Replica'lar PostgreSQL lease'i ve ortak saniyede en fazla bir HTTP başlangıcı
sınırını paylaşır. Her replica'da en fazla 2 eşzamanlı provider isteği ve yeniden
kullanılan JDK HttpClient havuzu vardır. Bağlantı timeout'u 3, istek timeout'u
8 saniyedir. IO/500/502/503/504 için en fazla 2 deneme; 401/403 için retry yoktur.
429, Retry-After saniyesi boyunca ortak cooldown oluşturur (başlık yoksa 60 sn).
V2 sorgularına başlanması için ayrıca 20 saniyelik fetch bütçesi vardır.
Kalıcı iş hataları 60 saniyeden başlayan exponential backoff + jitter ile
en fazla 6 saate çıkar. Bekleme sırasında DB bağlantısı veya transaction tutulmaz.

`billing_reconciliation` logları tamamlanan/hatalı/ertelenen iş, gecikmiş iş sayısı,
en eski gecikme, metadata eksiği ve batch süresini içerir. Kullanıcı, e-posta,
provider customer/transaction ID, token veya provider gövdesi eklenmez. Aynı
sayaç/gauge'lar yerel platform JMX üzerinde
`com.gorkem.vehicle_inspector:type=BillingReconciliation` adıyla erişilebilir.
Yeni public HTTP metrics endpoint'i veya uzak JMX portu açılmaz. Railway'de bu
sayaçların/logların toplanması ve alarm yönlendirmesi bu PR ile doğrulanmış değildir.
Operatör için öneri: ardışık hatalar, 15 dakikayı aşan due lag, büyüyen pending
ve sıfırdan büyük metadata_pending için alarm; bu eşikler deployment sonrası
gerçek trafik hacmiyle doğrulanmalıdır. Sayaçlar process restart'ında sıfırlanır.

Sınırlar: webhook'u da SDK/manual sync'i de hiç ulaşmayan ilk satın alma/transfer
alıcısını, bütün Free kullanıcıları sorgulamadan keşfetmek mümkün değildir.
Bilinen eski hesap ve satın alma kayıtları uzlaştırılır; bilinmeyen yeni alıcı
canonical SDK sync'i veya RevenueCat webhook replay'iyle keşfedilir. V1'de olmayan
paketlerin refund/reversal kontrolü doğrulanmış store metadata'sı ve V2
`customer_information:purchases:read` yetkisi gerektirir; eksik yetki/metadata
kredi veya borcu varsayımla değiştirmez. Manuel sync de aynı doğrulama yolunu
kullanır. Provider'daki gecikme/outage için sıfır gecikme garantisi yoktur.

Deployment/rollback prosedürü (uygulanmadı):

1. Staging'de V20→V21 Flyway, iki replica ve webhook replay/manuel sync kontrollerini
   çalıştırın. Production'da gerçekten ödeme kaydı bulunmadığı bilgisini yetkili
   operatör doğrulasın; bu görev production DB'ye bağlanmadı.
2. V21 öncesi doğrulanmış backup/PITR ve geri dönüş artifact'i bulunsun. Railway
   rollout'un eski/yeni writer overlap süresini kontrol edin. Kısa kontrollü
   billing cutover/drain tercih edin; migration tamamlanana kadar yeni backend
   readiness başarılı sayılmamalıdır. Eski writer'ların bitmesini bekleyin.
3. V21 trigger'ı V20 abonelik yazımlarını revision'a yansıtır ve yeni worker'ın
   o sırada aldığı snapshot'ı reddettirir. V20 kodu yeni snapshot watermark
   protokolünü bilmez: bu trigger, süresiz karışık sürümde bütün eski writer
   davranışlarının güvenli olduğunu kanıtlamaz. Eski uzun transaction'lar lock
   timeout/backoff oluşturabilir. Uzun süreli karışık writer çalıştırmayın.
4. Yeni sürümde health, Flyway sürümü, due lag/failure ve temiz ödeme akışını
   izleyin. Mevcut HMAC/authorization, sandbox allowlist veya V2 yetkilerini
   test geçirmek için gevşetmeyin. Canlı ödeme ile doğrulama bu çalışma kapsamında yoktur.
5. Rollback gerekiyorsa yeni scheduler/replica'ları durdurup in-flight işleri
   drain edin; ardından PR #56 artifact'ine dönün. V21'i drop/undo etmeyin,
   V1–V20 dosyalarını değiştirmeyin, ledger/bakiye/borç restore etmeyin.
   Ek tablolar/kolonlar eski backend'e additive uyumludur; yeni otomatik
   uzlaştırma durur ve webhook/manual sync eski davranışına döner.
   Tekrar ilerlemede 90 saniye içinde süresi dolan lease'ler yeniden alınabilir.

RevenueCat canlı ayarları kullanıcı tarafından doğrulandı: Restore Behavior
`Transfer to new App User ID`, ayrı sandbox restore davranışı kapalı,
Sandbox testing access `Anybody`. Bu PR dashboard ayarlarını değiştirmez.

- [RevenueCat V1 sözleşmesi](https://www.revenuecat.com/docs/api-v1)
- [RevenueCat V2 hız sınırı](https://www.revenuecat.com/docs/api-v2)
- [V2 satın alma sorgusu ve yetki](https://www.revenuecat.com/docs/api-v2/purchase)

Bu aşamadaki bağımlılık kontrolü (29 Kasım 2026): yalnızca paket adı/sürümü
paylaşılarak OSV'de 222 paket sorgulandı, sorgu hatası yok. Guava 33.1.0-jre
(1), OpenTelemetry API 1.62.0 (1) ve pypdf 6.19.0 (18) için toplam 20 advisory
bulundu; `--fail-on-findings` başarısız döndü. Bunlar bu PR'da dependency değişikliği
yapılmadan ayrı bağımlılık PR'ına bırakılmış mevcut risklerdir. npm kontrolü
32 moderate / 2 high bildirdi; mevcut dar Expo/Zod istisnası nedeniyle geçti.
İstisnanın sonu `2026-11-30T00:00:00Z` (30 Kasım 03:00 Türkiye); süresi
uzatılmadı ve kontrol kapatılmadı. Bu tarihten sonraki geçiş sonucu yeniden
kontrol edilmelidir. Güvenlik taraması temiz sonucu verilmemektedir.

Yerel doğrulama: tam backend turu 447 test, 0 failure/error, Docker bulunmadığı
için mevcut `AiAssistantBusinessConcurrencyIT` ve `AiAssistantServiceConcurrencyIT`
atlandı. Son ödeme değişiklikleri için ayrıca 85 test (PostgreSQL bütünlüğü,
12 uzlaştırma concurrency/regresyon senaryosu, scheduler ve servis/HTTP) geçti.
Yanıt gövdesi süresince concurrency sınırını da kapsayan son HTTP turu 6/6 geçti.
V20→V21 gerçek Flyway koruma testi geçti. Mobil 138/138, CI scriptleri 55/55,
yayın yapmayan OTA CLI fixture'ları 10/10 ve bağımlılık script unit testleri 5/5
geçti. İlk fixture uyarlama turlarındaki hatalar giderildi; güvenlik kontrolleri
gevşetilmedi. PostgreSQL testleri yalnızca localhost'taki disposable veritabanları
üzerinde yürütüldü. GitHub sonuçları PR üzerinde ayrıca takip edilir.

## Sağlayıcı belgeleri

- [Play Integrity kurulumu](https://developer.android.com/google/play/integrity/setup)
- [Standard requests](https://developer.android.com/google/play/integrity/standard)
- [Device Recall](https://developer.android.com/google/play/integrity/device-recall)
- [RevenueCat customer API](https://www.revenuecat.com/docs/api-v1/customers)
- [RevenueCat non-subscriptions](https://www.revenuecat.com/docs/platform-resources/non-subscriptions)
- [RevenueCat restore davranışı](https://www.revenuecat.com/docs/projects/restore-behavior)
