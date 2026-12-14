# Devam notları (2026-12-13)

> 2026-12-15: Bu dosya 13 Aralık durumunu anlatır. Güncel çalışma, 0.2.0 değişiklikleri ve doğrulama sonuçları için `GECE-NOTLARI.md` dosyasına bakın.

Bu dosya commit edilmedi. Yol haritası: "hepsini sırayla yapalım".

## Durum

| # | İş | Durum |
|---|----|-------|
| 1 | CI (`.github/workflows/ci.yml`) | Yerelde commit edildi, **push edilmedi**. gh token geçersiz, kullanıcının `gh auth login -h github.com -w` çalıştırması gerekiyor. |
| 2 | Uyumluluk taraması (`tools/compat-scan.ps1`) | İlk tam tarama bitti. Düzeltmeler yazıldı, ama yeniden tarama yarıda durduruldu. |
| 3 | Uzun yüklemede zaman aşımı | Analiz edildi: vanilla'da yalnız 15 sn keepalive var ve Pulse onu netty'de yanıtlıyor. `pulse.test.extraLoadMs` kancası JoinFlow'a eklendi; **test edilmedi**. |
| 4 | Kapatılabilir modlar (`LiveMixins.keepShape`, `pulse.keepStructuralMixins`) | Derleniyor; **oyunda test edilmedi**. Plan: A→B→A sunucu geçişi, JEI ve Lithium kapanmalı. |
| 5 | Onay ekranı ve önbellek arayüzü | Başlanmadı. |
| 6 | README, wiki, TESTING, commit, push | Başlanmadı. |

GitHub Wiki hâlâ bekliyor: kullanıcı https://github.com/ali975/pulse/wiki adresinde "Create the first page" butonuna tıklamalı.

## İlk tam taramanın sonuçları (37 mod)

**OK (23):** entityculling, cloth-config, yacl, entitytexturefeatures, not-enough-animations, reeses-sodium-options, 3dskinlayers, continuity, geckolib, simple-voice-chat, dynamic-fps, collective, mouse-tweaks, balm, no-chat-reports, sound-physics-remastered, chat-heads, krypton, clumps, controlling, shulkerboxtooltip, moreculling, terrablender

**Tarama aracından kaynaklanan sahte hatalar.** Tarama sürerken derleme kırıktı; bu modlar yeniden denenecek:
- ferrite-core
- immediatelyfast
- zoomify (26.3 sürümü yok)

**Gerçek hatalar ve kök nedenleri:**

- **iris:** Iris, yüklenmiş `GpuFormat` enum'una yeni sabit ekliyor; çalışan oyunda bu mümkün değil.
  - Düzeltme: `StartupOnly.java` bu modu yükleme öncesinde temiz bir hatayla reddediyor ("yalnız başlangıçta yüklenebilir").
- **Erken oluşmuş nesneler.** Bu nesnelerde mixin alan başlatıcıları ya da kurucu enjeksiyonları hiç çalışmamış:
  - sodium-extra: `GameRenderer.paniniProjection`
  - architectury-api: `Gui.setScreenCancelled`
  - badoptimizations: `Lightmap` kurucu `@Inject`
  - presence-footsteps (kirin): `Screen.bounds`
  - lambdynamiclights (spruceui): `Screen.beforeInitEvent`
  - Düzeltme:
    - `LivePool.java` canlı nesneleri tarıyor: registry'ler artı `Minecraft` singleton'ından erişilebilen nesne grafiği.
    - `LateMixinCompat.initializeInstanceFields` artık bu havuzu kullanıyor.
    - Yeni `replayConstructorInjections`, `<init>` içine yapılan `@Inject` handler'larını mevcut nesnelerde yeniden çalıştırıyor. Argümanlar havuzdaki tek örnekten alınıyor.
    - Not: `Screen` alt sınıflarında `instancesOf` yalnızca tam hedef sınıfı değil, tüm alt sınıfları da kapsıyor.
- **xaeros-minimap:** Fabric API'nin PiP renderer kaydı donmuş ("Too late to register").
  - Düzeltme: `LatePictureInPicture.java` yükleme sırasında kaydı açıyor, sonra yeni renderer'ları çalışan `GuiRenderer` içine ekliyor.
- **xaeros-world-map:** `OldFormatSupport.loadVanillaStates` içinde `Optional.get` hatası. **İncelenmedi.**
- **entity-model-features:** JBR JVM çöküşü ("guarantee old method not detected", `ciMethod.cpp`). JIT ile yeniden tanımlama arasında bir JVM hatası; zor. Ayrıca `DragonFireballRenderer` için static init uyarısı var.
- **c2me-fabric:** Mixin uygulanırken takıldı ve sonuç gelmedi. **İncelenmedi.** Muhtemelen başlangıç-only olarak işaretlenmeli.
- **inventory-profiles-next:** `fabric-language-kotlin` eksikti; bu tarama aracının hatası.
  - Düzeltme: tarama artık jar içindeki `fabric.mod.json` "depends" alanını okuyor (`$knownSlugs`).

## Kaydedilmemiş değişiklikler (pulse repo)

- `core/build.gradle.kts`: `serverScan` run'ı.
- `tools/compat-scan.ps1`
- `core/run-server-scan/`: **commit etme.**
- `JoinFlow.java`: `extraLoadMs` test kancası.
- `LiveMixins.java`: `keepShape`, `KEEP_STRUCTURAL`, `LivePool` kullanımı.
- `LateMixinCompat.java`: havuz kullanımı ve kurucu enjeksiyonlarını yeniden çalıştırma.
- `LiveModLoader.java`: `StartupOnly` kontrolü ve `LatePictureInPicture`.
- Yeni dosyalar: `LivePool.java`, `StartupOnly.java`, `LatePictureInPicture.java`.

Son derleme başarılı; tek uyarı kullanılmayan `pip` değişkeni. **Bu düzeltmelerin hiçbiri oyunda doğrulanmadı.**

## Sıradaki adım

1. Yeniden taramayı çalıştır. Log: `scan-re.log`; ilk taramanın yedeği `core/run/compat/results-full.json`.
   ```
   iris,ferrite-core,immediatelyfast,xaeros-minimap,architectury-api,sodium-extra,entity-model-features,xaeros-world-map,lambdynamiclights,inventory-profiles-next,presence-footsteps,badoptimizations,c2me-fabric,modmenu,jade
   ```
   `JAVA_HOME` ayarlı olmalı: `C:\Program Files\Java\jdk-25.0.4`.
2. Sonuçlara göre devam et: xaero world map, c2me, EMF.
3. Madde 3 ve 4'ü oyunda test et. Sonra madde 5 ve 6.
