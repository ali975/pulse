# Pulse 0.2.0 — gece çalışma notları (2026-12-15)

Bu dosya gece boyunca yapılan işin özeti ve kalan işlerin listesidir. Kullanıcıya yönelik tam
değişiklik listesi `CHANGELOG.md` dosyasındadır.
Yayın: 2026-12-15'te çalışma dalı `main`'e fast-forward ile alınıp herkese açık `origin` deposuna
(`ali975/pulse`) push edildi; `v0.2.0` tag'i ve GitHub Pre-release yayınlandı. Geliştirme dalı:
`overnight/pulse-0.2.0`. Özel yedek: `https://github.com/ali975/pulse-backup` (`backup` remote'u, özel repo).
Yedekleme döngüsü düşük bellek nedeniyle sistem tarafından durduruldu; değişiklikler elle commit + push
ediliyor (her doğrulama turundan sonra `backup` remote'una push).

## Analiz

8 okuyucu ajan + 16 doğrulayıcı + 1 eksik-tarama ajanı (26 ajan) Pulse'ı inceledi ve 95 ham bulgudan
92 doğrulanmış/plausible sonuç üretti (18 yüksek, 47 orta, 26 düşük, 1 bilgi; 3 refuted).
Birleşik rapor çalışma kopyasında: `build/overnight/merged_findings.md` (gitignore'da).

## Yapılan düzeltmeler

### Ağ / protokol / rıza / güven
- **TrustStore anahtarı:** `JoinFlow.serverKey()` artık sunucunun MOTD'sini değil, yapılandırma
  paket dinleyicisinden okunan gerçek `ServerData` adresini kullanıyor (`server:<host>:<port>`,
  Realms/LAN önekleriyle; `ServerData` yoksa bağlantının uzak soket adresi). MOTD yalnızca bilgi amaçlı
  gösteriliyor. `JoinFlow.ServerIdentity` bunu taşıyor; `PulseClient` manifest alıcısında yakalıyor.
- **Rıza ekranı:** tüm modlar listelenir, fare tekeri / PageUp-PageDown / Home-End ile kaydırılır; her
  satırda mod id'si, adı, sürümü, boyutu ve SHA-256 öneki gösterilir; kesilme yok. Başlık sunucu adresi.
- **Jar-meta doğrulama:** indirilen her jar `loadAll` aşamasında yeniden hash'lenir ve
  `fabric.mod.json` içindeki id/sürüm manifestle karşılaştırılır; uyuşmazlık yüklemeyi reddeder.
  Trust yalnızca başarılı yüklemeden sonra yazılır; reddedilen/başarısız jar güvenilir işaretlenmez.
- **Payload sınırları:** `Manifest`/`Request` içindeki dışarıdan gelen VarInt sayıları ve sha256/id
  biçimleri sınırlarla doğrulanır; `ArrayList` önyüklemesi sınırlandı. `FileData` yalnızca istemcinin
  beklediği dosyalar ve o dosyanın beyan edilen boyutu kadar çözülür (`PulseTransferGuard`), ayrıca
  Fabric'in paylaşılan `allowPayloadDecode` yüklemi ile rıza/istek öncesi büyük payload'lar
  çözülmeden reddedilir. `MAX_FILE` 256 MiB → 64 MiB. `Result` mesajı 4096 karaktere kırpılır.
- **İstemci akışı:** yinelenen manifest yok sayılır (ekran/onay takası engellendi); bağlantı kesilmesi
  ve yeni bağlantı başlangıcında akış iptal edilir (`mc.execute` kuyruğundaki bayat görevler);
  dosya başına 120 sn tamamlanma zaman aşımı (`pulse.transferTimeoutMs`), iptal edilebilir
  `LoadingScreen` (Esc/Cancel); sonuç gönderimi kapalı oturumda patlamaz; başarısız sonrası sunucu
  bağlantıyı kapatmazsa 5 sn içinde yerel bağlantı kesilir; indirme/kaydetme hataları sunucuya
  yerel yol sızdırmaz; sürüm çakışması mesajı sunucuya sürüm numarası göndermez.
- **Sunucu:** `fabric-*` öneki yerine yalnızca gerçek Fabric API modülleri (Fabric API jar'ının
  içindeki `META-INF/jars` + `getContainedMods`) hariç tutulur → `fabric-language-kotlin` artık
  gönderilir. Sunucu jar boyutları `MAX_FILE` ile sınırlanır. Request işleyicisi: yalnızca manifestte
  duyurulan sha'lar, tekilleştirme, bağlantı başına tek gönderim, 64 MiB sınırı; dosya okuma/ paketleme
  Netty olay döngüsünden sanal iş parçacığı havuzuna taşındı. `completeTask` sunucu thread'inde
  çağrılır. LAN'a açılmış entegre sunucular artık atlanmaz (`isPublished()` kontrolü).

### Canlı yükleme / mixin / oturum
- **Nested jar'lar:** `LiveMod.parentId` eklendi; `collect` nested ağacını canlandırır; `LiveSession`
  keep kapanışı (wanted + sticky köklerden) DEPENDS + provides + nested çocukları kapsar; `unwanted`
  nested kütüphaneleri kapatmaz; `revive` nested kütüphaneleri geri getirir.
- **Bağımlılık kuralları:** yalnızca `DEPENDS` zorunlu; `RECOMMENDS/SUGGESTS/CONFLICTS/BREAKS`
  bağımlılık sayılmaz. Aynı batch/revive içindeki sürüm kısıtları ve `provides` doğrulanır;
  `CONFLICTS`/`BREAKS` mevcut/yüklü/aktif modlara karşı denetlenir. Sıralama `provides` çözer.
- **İşlemsel switch-off/on:** `LiveSession.deactivate/reactivate` hata durumunda eski durumu geri
  yükler ve hatayı döndürür; `JoinFlow` hata varsa join'i başarısız eder. İlk yüklemede hata olursa
  `LiveSession.rollback` (force toggle) çalışır ve hiçbir yarım mod `LOADED`'a yazılmaz → tekrar
  bağlantı yeniden dener. Başarısız mod `LOADED`'da aktif kalmaz.
- **Yeniden inşa edilen sınıflarda guard'lar:** `sources` artık yalnızca o çağrıda eklenen config'ler
  değil, `ACTIVE` tüm Pulse config'leri; başka bir mod yüzünden yeniden inşa edilen sınıflarda
  Sodium/Lithium guard prologları korunur. `toggle` kapatmada da kaynakları geçirir.
- **Mixin hazırlık hataları:** `register` kabul edilmeyen config adını hata verir; `checkPrepared`
  plugin'siz config'lerde beklenen/kalan mixin sayısını karşılaştırıp farkı uyarı olarak loglar (isteğe bağlı
  hedefi olmayan mixin'ler örn. JEI/Amecs meşru olarak düşebildiği için hata değil).
- **keepShape/lazy sınıflar:** varsayılan davranış `-Dpulse.keepStructuralMixins=true` (eski, uzun süre
  test edilmiş davranış: yapı değiştiren mixin'li modlar restart'a kadar açık kalır). `false` seçilirse
  keepShape devrede; `keptReason` artık Pulse'ın yeniden tanımlamadığı geç yüklenmiş hedef sınıfları
  da "açık kal" sayar; `keepShape` önceki bayt yoksa üye silen yeniden tanımlamayı reddeder.
  Enum'a alan ekleme sessiz uyarı yerine hata üretir.
- **LateMixinCompat altyapısı:** abstract mixin alias'ları somutlaştırılır (abstract metotlara stub),
  `$self()` çağrıları gerçek hedef nesneyi döndürecek şekilde yeniden yazılır; Object dışı superclass
  korunur; yeniden adlandırılmış mixin alanları eşlenir; constructor replay artık alan olmasa da
  çalışır (ilk yüklemede tüm nesneler, yeniden etkinleştirmede varsayılana sahip olanlar);
  `locals=CAPTURE_*` işleyicileri atlanır.
- **StartupOnly:** env'e göre yalnızca ilgili client/server mixin listesi taranır; class tweaker
  `extend-enum` satırları da reddedilir; `loadedEnums()` try içinde; enum sabiti sezgisi final+UPPER_CASE
  ile daraltıldı.
- **Class tweaker hedef ayrıştırma:** `inject-interface`/`extend-enum` için hedef sınıf `parts[1]`,
  diğerleri `parts[2]`.
- **LivePool:** sınıf başına alan listesi `ClassValue` ile önbelleklenir; `Optional`/`AtomicReference`
  açılır; toplu kopyalama yerine sınırlı dolaşma; tüm çekilen nesneler LIMIT'e sayılır; tarama sırasında
  `LivePump.tick()` çağrılır.

### Gece ikinci tur: mixin çakışmaları, inner class ve adaptörler (2026-12-15)
- **Mixin kilit sırası (c2me deadlock):** `LiveMixins.apply`/`toggle` artık önce Mixin transformer kilidini,
  sonra processor kilidini alıyor (`MixinTransformer.transformClass` ile aynı sıra). c2me config plugin'i
  worker thread başlatıp sınıf yüklerken render thread processor'ı tutup transformer'ı bekliyordu; karşılıklı
  kilitlenme oluşuyordu. Yerel yükleme: 214 mixin / 21 config, 94 sınıf, 29 LiveMod, 0 hata; uçtan uca
  `compat-scan c2me-fabric`: **OK** (29 mod, 95 sınıf, 3080 ms / 4439 ms).
- **Mixin inner class'ları:** alias kopyaları mixin'in iç/anonim sınıflarını `dev.pulse.lateinit` altına
  taşıyıp referansları yeniden eşliyor (nest öznitelikleri kaldırılır, private üyeler açılır). c2me'nin
  `ThreadLocal` static alanı (`MixinBlock$1`) artık başlatılıyor; `LateMixinCompatTest` bunu kapsıyor.
- **`@Shadow` instance alanları:** alias'lardaki GETFIELD/PUTFIELD, `LateAccess` yansıma köprüsüyle
  üretilen alıcı/ayarlayıcı yardımcılara yönlendiriliyor; primitive kutulama/açma dahil. Record static
  alanları için yansıma geri dönüşü eklendi. Bu sırada test sayısı 34'e çıktı (12 installer, 22 core).
- **FerriteCore:** Mevcut blok durumları `StateHolder.owner` kimliğine göre gruplanıp
  `FastMapStateHolderImpl.initializeFastMap` çağrılıyor (1286 grup / 35 723 durum); tarama **OK**
  (1 mod, 11 sınıf, 1062 / 2312 ms).
- **Sodium Extra:** `animatedTexturesStates` atlastaki animasyonlu sprite sırasıyla eşlenip hem Sodium
  Extra `sprite` hem Sodium `parent` alanları dolduruluyor (63 durum / 63 parent); tarama **OK**
  (3 mod, 95 sınıf, 2704 / 4007 ms).
- **Xaero's Minimap:** geç pip renderer kaydı (`LatePictureInPicture`) çalışan GUI renderer'a ekleniyor;
  tarama **OK** (2 mod, 8 kayıt, 28 sınıf, 2477 / 4401 ms).
- **Xaero's World Map:** quick-play sırasında ilk `LoadingOverlay` hâlâ solarken `reloadResourcePacks()`
  erteleniyordu; `ClientRefresh.clearFadingLoadingOverlay` yüklemesi bitmiş (`fadeOutStart != -1`)
  overlay'i kaldırıp kaynak yeniden yüklemeyi hemen başlatıyor; modun `vanilla_states.dat` dosyası
  ilk tick'ten önce hazır oluyor. Tarama **OK** (2 mod, 4 kayıt, 22 sınıf, 2311 / 3484 ms).
- **Entity Model Features (bilinen VM sınırı):** 104 mixin / 2 config, 95 sınıf, 0 Pulse hatası; ancak
  JBR 25.0.4 b508.27 C2 derleyicisi `ciMethod.cpp:749 guarantee(CURRENT_THREAD_ENV->jvmti_state_changed())
  failed: old method not detected` ile çöküyor (enhanced redefinition'ın dolaylı etkilediği alt sınıf
  metotları; 1095 sınıf yeniden tanımlandı). İki kez yerel yükleme ve tarama ile tekrarlandı; Pulse mixin
  hatası değil, çalışma zamanı sınırı olarak belgelendi.
- **Tarama sonuçları:** `sodium-extra`, `ferrite-core`, `c2me-fabric`, `xaeros-minimap`,
  `xaeros-world-map`, `zoomify` (24 mod, 12 sınıf, 1875 / 3219 ms) artık **OK**; `iris` önceden temiz
  ret; `entity-model-features` yukarıdaki VM sınırı nedeniyle FAIL (36 OK / 2 FAIL).

### Installer / yapı / test
- Sürüm `0.2.0`; Minecraft/loader/installer sürümleri `gradle.properties` → `pulse-installer.properties`
  ile installer'a gömülür (profil id, URL, User-Agent, yardım metni).
- İndirme gövdesine 60 sn hareketsizlik zamanlayıcısı + 512 MiB sınır (`copyWithTimeout`).
- ZIP/TAR çıkarma: giriş sayısı/açılmış boyut sınırları, gerçek yol (`toRealPath`) tabanlı symlink
  zinciri koruması, symlink üzerine yazma reddi, metadata boyut sınırı, hardlink `NOFOLLOW_LINKS`.
- Runtime ve Fabric profili doğrulanmadan jar'ların üzerine yazılmaz; geçerli Fabric profili çevrimdışı
  yeniden kullanılır; Fabric profili alan/URL host/JVM argümanı/checksum doğrulamasından geçer.
- `.pulse-backup` yalnızca yoksa oluşturulur; geçici runtime arşivi başarılı çıkarmadan sonra silinir;
  eski `.pulse-jbr-*` klasörleri temizlenir; mevcut runtime ile yanlış `--runtime-archive` verilirse
  SHA-512 yine denetlenir.
- Headless ortamda argümansız çalıştırma kurulum yapmaz, yardım yazdırıp çıkar.
- Test altyapısı: JUnit 5 bağımlılığı, `useJUnitPlatform`; 22 birim testi (payload sınırları, trust
  deposu, LateMixinCompat alias/abstract/$self, class tweaker ayrıştırma, Json, Fabric profili
  doğrulama, TAR/ZIP güvenliği, indirme limitleri, launcher profili/backup).
- CI: `gradlew` git index'inde 100755; CI yorumu düzeltildi; `./gradlew build` testleri de koşar.
- `TestHarness`: config aşamasında reddedilen join artık `pulse.test.quit=true` ise 60 tick sonra çıkar
  (compat-scan 420 sn takılmaz).
- `tools/compat-scan.ps1`: server.properties portu/online-mode/level-type yazılır; her mod için
  world+config temizlenir; bilinmeyen jar-bağımlılıkları Modrinth'te denenir; Fabric olmayan zorunlu
  bağımlılık satırı taramayı düşürmez (uyarı); `Join content FAILED:` yakalanır; sonuçlar slug'a göre
  birleştirilir; SCAN-ERROR satırında mod adı görünür; results.md her adımda güncellenir.

## Doğrulama

- `./gradlew build --warning-mode all`: BUILD SUCCESSFUL, 0 uyarı.
- Birim testleri: 34/34 geçti (installer 12, core 22).
- Oyun içi hop testi (A: 8 mod → A → B: 3 sentetik → A), boş önbellekle,
  `-Dpulse.autoTrust=true`: ilk join 390 mixin / 9 config, 196 sınıf, 5 kayıt, 40 tuş ataması,
  0 hata, canlı yükleme 4419 ms (toplam 6360 ms). B'de AppleSkin kapatıldı (1 listener, 8 sınıf,
  0 hata); A'ya dönüşte AppleSkin yeniden açıldı (1 listener, 8 sınıf, 0 hata, 1489 ms / 3323 ms).
  JEI, MezzConfig, Lithium, Sodium beklendiği gibi açık kaldı. Loglar: `core/run/overnight-hop/`,
  `core/run/logs/latest.log` (çalışma kopyasında `build/overnight/hop-run5-reports/`).
- Consent testi (autoTrust olmadan): ekran görüntüsü `/core/run/overnight-consent/screenshots/shot-consent.png`,
  `pulsetest.consent.shown/accepted=true`, 3 sentetik mod 949/1172 ms'de yüklendi, 0 hata.
  `trust.json` anahtarı `server:localhost:25566` (MOTD değil), yalnızca başarılı yüklemeden sonra yazıldı.
  İlk ekran görüntüsünde alt satır kırpılmıştı; düzeltildi ve tekrar görsel kontrol edildi.
- Nested jar localLoad testi (`balm` + içindeki `kuma_api`): 55 mixin / 5 config, 35 sınıf,
  0 hata, 1548 ms; iki mod da ayrı LiveMod olarak yüklendi
  (`core/run/overnight-local/report-local.txt`).
- Abstract mixin + nested jar localLoad testi (`lambdynamiclights` + `PresenceFootsteps` ve 7 iç içe
  kütüphane: `spruceui`, `kirin`, `yumi_*`, `pridelib`, `lambdynlights_api`): 49 mixin / 8 config,
  52 sınıf, 0 hata; mevcut 2 `Screen` nesnesine 18 alan değeri kopyalandı (soyut `spruceui`
  `ScreenMixin`'in `$self()` kurucusu ve `kirin` `MixinScreen`'in MC superclass'lı kurucusu artık
  çalışıyor), başlık ekranı çizilmeye devam etti
  (`core/run/overnight-local-abs/report-local.txt`).
- Compat-scan (`iris`): 30 sn'de temiz ret (`StartupOnly`: GpuFormat enum), 420 sn takılma yok;
  `jade`: OK, 51 sınıf, 1 kayıt, 1902 ms, 0 hata; server.properties üretildi, dünya/config temizlendi,
  `results.json` 37 satırı korudu.
- FLK manifest testi: `run-server-scan` mods/ içine `fabric-language-kotlin` + `InventoryProfilesNext`
  + `libIPN` konunca manifest `[fabric-language-kotlin, inventoryprofilesnext, libipn]` olarak
  yayınlandı (eski `fabric-*` öneki filtresi düzeltildi). Aynı üç jar ile localLoad: 16 LiveMod
  (FLK + 13 iç içe Kotlin kütüphanesi + libIPN + IPN), 23 mixin / 2 config, 20 sınıf, 0 hata,
  Kotlin language adapter çalıştı (`core/run/overnight-local-flk/report-local.txt`).
- Installer izole kurulum testi (`build/overnight/inst-e2e`, yerel JBR arşivi, `--platform windows-x64`):
  ilk kurulum başarılı, `keep` profili + `settings` korundu, `.pulse-backup` orijinal dosyayı içeriyor;
  ikinci çalıştırma runtime ve Fabric profilini yeniden kullandı, backup'a dokunmadı; mevcut runtime
  varken bozuk `--runtime-archive` SHA-512 hatasıyla dönüp değişiklik yapmadan çıktı (exit 1);
  headless argümansız çalıştırma kurulum yapmadan yardım yazdı.

## Düzeltme sonrası yeniden doğrulama

- Aynı 8 modlu hop testi (boş önbellek, A→A→B→A) düzeltmelerden sonra tekrar geçti: ilk join
  390 mixin / 9 config, 196 sınıf, 5 kayıt, 0 hata, canlı yükleme 3882 ms (toplam 5699 ms);
  B'de AppleSkin kapandı (8 sınıf, 0 hata); A'da 596 ms'de geri açıldı (toplam 2411 ms, 0 hata —
  catch-up kaynaklarını daraltmak yeniden açılışı ~1.5 sn'den ~0.6 sn'ye indirdi). Tek yeni log
  satırı uyarı: JEI'nin isteğe bağlı Amecs mixin'i hazırlıkta düşüyor (hata değil).
- Installer, `launcher_profiles.json` olmayan boş bir dizinde yeniden denendi: ilk kurulum `{}`
  `.pulse-backup` yazdı, ikinci çalıştırma runtime/Fabric profilini yeniden kullandı ve yedeği
  korudu.
- keepShape opt-in (`-Dpulse.keepStructuralMixins=false`) + sentetik alan-ekleyen Hud mixin'i ile
  A→B→A hop testi: ilk birleşmede 1 sınıf, Hud'daki mevcut nesneye 1 alan kopyalandı (0 hata);
  B'de structtest kapatıldı (1 sınıf, 0 hata, alan şekli korundu), B'nin kendi Hud mixin'i aynı
  sınıfı yeniden inşa etti (0 hata); A'da structtest 774 ms'de geri açıldı (toplam 3467 ms, 0 hata),
  çökme yok (`core/run/overnight-keeps/report-hop2.txt`).
- Rollback + aynı süreçte tekrar bağlanma testi (`pulse_retrytest` geçici modu: Hud mixin'i +
  ilk çağrıda hata atan, ikincide geçen client entrypoint): ilk deneme 1 mixin uyguladı ve rollback
  oldu; aynı süreçte yeniden bağlanınca mixin yeniden kaydedilip hazırlandı (Mixin'in statik
  `globalMixinList` temizliği de gerekliydi), 1 sınıf yeniden inşa edildi, entrypoint ikinci kez
  başarılı oldu; sonuç `ok: 1 mods, 1 classes rebuilt, load 702 ms, total 2189 ms`, 0 hata
  (`core/run/overnight-retry/report-join.txt`).
- Compat-scan `lambdynamiclights` (script düzeltmesi sonrası): OK; sunucu manifesti tek üst düzey
  mod (`lambdynlights`) yayınladı, istemci jar'ı ve içindeki 7 nested kütüphaneyi indirip canlı
  yükledi (8 mod, 37 mixin / 6 config, 39 sınıf, mevcut Screen üzerinde 7 alan, 0 hata, 2848 ms).
- Compat-scan `inventory-profiles-next`: OK; manifest `[fabric-language-kotlin, inventoryprofilesnext, libipn]`,
  istemci 16 modu canlı yükledi (22 sınıf, 0 hata, 1934 ms / 3717 ms) — FLK manifest düzeltmesinin uçtan
  uca kanıtı.

## Bağımsız öz-inceleme (03:00–03:25)

0.2.0 farkı 3 gözden geçirici + çürütme doğrulayıcısıyla ayrıca tarandı; 16 bulgunun tamamı
doğrulandı. Düzeltilenler:
- **Yüksek:** çoklu dosya indirme yarışı (tamamlanma artık ana thread'de sayılıyor; `loadAll` bir
  kez çalışıyor); rollback sonrası Mixin'in statik `registeredConfigs` / `Config.allConfigs` /
  bekleyen kuyruğu unutulmadığı için tekrar bağlantıda mixin config'lerinin yeniden kaydı
  başarısız oluyordu (`LiveMixins.forget`).
- **Orta:** catch-up yalnızca yeni uygulanan/yeniden açılan config'lerin kaynaklarıyla yapılıyor
  (guard'lar hâlâ tüm aktif kaynakları kullanıyor); `checkPrepared` artık gerçek
  `IMixinConfig.getPlugin()` sonucunu kontrol ediyor; sayı uyuşmazlığı hata değil uyarı (JEI'nin isteğe
  bağlı Amecs mixin'i gibi hedefi olmayan mixin'ler meşru olarak düşüyor); `CONFLICTS`/`BREAKS`
  kurulu ve revive edilen modların beyanları için de iki yönlü denetleniyor; paylaşılan nested
  jar'lar tüm ebeveyn id'lerini tutuyor (`parentIds`); TAR symlink/hardlink oluşturma dosya
  çıkarmadan sonraya ertelendi ve hedefler bileşen bileşen gerçek yola çözülüyor; hardlink
  kopyaları bütçeye sayılıyor; `compat-scan` bilinmeyen jar bağımlılıklarında/Modrinth 404'te
  satırı düşürmüyor.
- **Düşük:** kök `.`/`./` dizin girdileri kabul ediliyor; launcher profili hiç yokken de ilk
  kurulumda `{}` yedeği yazılıyor; manifestte yinelenen sha reddediliyor; 128 karaktere kırpılan
  sürümler kurulu mod karşılaştırmasında da eşleşiyor; dokümanlar 120 sn'nin "tamamlanmış dosya
  başına" zaman aşımı olduğunu ve geç yüklenen hedeflerde yalnızca alan ekleyen mixin'lerin modu
  açık tuttuğunu doğru yazıyor.

## Bilinen kalan sınırlar / yapılacaklar
- `LateMixinCompat` `@Inject(target=@Desc(...))` seçicilerini, `@Shadow` statik/örnek alanlarını
  (örnek alanlar `LateAccess` yansıma köprüsüyle; primitive kutulama dahil), record static alan
  geri dönüşünü, mixin inner class alias'larını ve yalnızca CallbackInfo alan statik `<clinit>`
  `@Inject` işleyicilerinin replay'ini destekliyor (birim testleri var); ilkel argümanlı constructor
  hook'ları ve `locals=CAPTURE_*` hâlâ replay edilmiyor.
- `keepShape` opt-in (`-Dpulse.keepStructuralMixins=false`) oyun içi A→B→A hop testiyle doğrulandı;
  varsayılan eski güvenli davranış.
- `EventReplay` yaşam döngüsü dinleyicileri artık geç kaynak yeniden yüklemesi tamamlandıktan sonra replay ediliyor (normal başlangıçla aynı sıra).
- Installer'ın `javaArgs` içindeki tırnaklı `-javaagent` yolu resmî launcher'ın ayrıştırmasıyla
  test edilmedi (özellikle macOS boşluklu yol).
- Forge/NeoForge yok; yalnızca MC 26.3 + Fabric.
- Compat taraması: 38 satır (36 OK, `iris` temiz ret, `entity-model-features` JBR C2 VM hatası; `zoomify` OK);
  Xaero minimap/world map, c2me, sodium-extra, ferrite-core düzeltildi; EMF için JBR 25.0.4
  b508.27 `ciMethod.cpp:749` çökmesi bir VM sınırı (daha yeni JBR ile denenmeli).
