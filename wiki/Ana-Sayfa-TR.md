# Pulse (Türkçe)

Pulse, deneysel bir Fabric 26.3 yükleyicisidir. Bir Pulse sunucusuna katıldığınızda, sunucunun ihtiyaç duyduğu modlar onayınızla indirilir ve çalışan Minecraft istemcisine, oyunu yeniden başlatmadan yüklenir. Pulse, resmi Minecraft başlatıcısında bir profil olarak kurulur; ayrı bir başlatıcı değildir.

## Normal Fabric kurulumundan farkı

Normal Fabric kurulumunda modlar oyun başlamadan önce `mods/` klasöründe bulunur ve açılışta yüklenir. Pulse'ta modlar sunucudan gelir ve yapılandırma aşamasında (configuration phase) çalışan oyuna yüklenir. Sunucudan ayrılmak tek başına bir şeyi değiştirmez; bir sonraki sunucunun manifesti belirler: ihtiyaç duyulmayan modlar kapatılır, daha önce kapatılmış ve ihtiyaç duyulan modlar önbellekten yeniden açılır (modların başlangıç kodları yeniden çalıştırılmaz) ve vanilla bir sunucu ya da tek oyunculu dünya tüm açık modları kapatır.

## Kurulum

1. Installer jar'ı Java 17 veya üstüyle çalıştırın:

   ```powershell
   java -jar installer\build\libs\pulse-installer-0.2.0.jar
   ```

2. Installer, Minecraft dizininde ayrı bir `pulse` oyun klasörü oluşturur; Pulse, agent ve Fabric API'yi kurar; platforma uygun JBR 25'i indirip SHA-512 ile doğrular ve `launcher_profiles.json` dosyasına **Pulse 26.3** profilini ekler.
3. Resmi Minecraft başlatıcısını açın ve **Pulse 26.3** profilini seçin.
4. Bir Pulse sunucusuna katılın; açılır-kaydırılır mod listesini (id, ad, sürüm, boyut ve SHA-256 öneki; başlıkta gerçek sunucu adresi) inceleyip onaylayın. Güven kararları sunucu adresi başına `.pulse/trust.json` dosyasında saklanır; her jar'ın `fabric.mod.json` id/sürüm bilgisi manifestle eşleşmeden yüklenmez.
5. Agent'ı `mods/` klasörüne kopyalamayın.

CLI ile sessiz kurulum:

```powershell
java -jar installer\build\libs\pulse-installer-0.2.0.jar --cli --minecraft-dir C:\path\to\test-minecraft
```

`--runtime-archive` ile platformun `.zip` veya `.tar.gz` JBR arşivi yerelden verilebilir; SHA-512 denetimi yine yapılır. Kurulu bir düzende yeniden çalıştırma çalışma zamanını ve geçerli Fabric profilini yeniden kullanır (ağ gerekmez). Installer normalde platformu kendisi seçer; testler için `--platform <id>` seçeneği vardır. Grafik arayüzü olmayan ortamda argümansız çalıştırma kurulum yapmaz, yardım yazar.

Ayrıntılı adımlar için [Installing Pulse](Installing-Pulse) sayfasına bakın.

## Kaldırma

Başlatıcıdan **Pulse 26.3** profilini silin, Minecraft dizinindeki `pulse` klasörünü ve `runtime/jbr-25.0.4-…` çalışma zamanı klasörünü kaldırın. Özel bir dizine kurduysanız bunları o dizinin içinde silin.

## Sınırlar

- Yalnızca Minecraft 26.3 ve Fabric kapsanıyor. Installer `windows-x64`, `windows-aarch64`, `linux-x64`, `linux-aarch64`, `osx-x64` ve `osx-aarch64` platformlarını destekler ve uygun çalışma zamanını kendisi seçer; yalnızca Windows x64 gerçek bir oyunda çalıştırıldı. Linux ve macOS çalışma zamanları çıkarılıp doğrulandı, ancak oyun orada çalıştırılmadı.
- Bu deneysel bir prototiptir; evrensel mod uyumluluğu iddiası değildir.
- Aynı modun iki farklı sürümü aynı oturumda yüklenemez; sürüm değiştirmek için oyunu yeniden başlatın.
- Bir mod tamamen kapatılır ya da hiç kapatılmaz; kapatma/açma işlemseldir (hata olursa mod eski durumunda kalır ve katılım temiz bir hatayla reddedilir). Şu durumlarda yeniden başlatmaya kadar açık kalır: motor parçası değiştiren modlar (Sodium gibi), yüklü sınıflara alan ekleyen mixin'ler (testte Lithium ve JEI), açık kalan bir modun bağımlı olduğu mod (JEI için MezzConfig) ve mixin'leri geldikten sonra yüklenip alan ekleyen hedef sınıflar. Jar içi (jar-in-jar) kütüphaneler ebeveyn modla birlikte kapanır/açılır. `-Dpulse.keepStructuralMixins=false` deneysel üye-koruyan kapatmayı açar.
- Zaten yüklü bir enum'a alan ekleyecek mixin'ler yeniden başlatmaya kadar uygulanmaz (testte Lithium ve Sodium'un `Direction` mixin'leri); yeni düzenle bir enum'u yeniden tanımlamak sabitlerini bozar.
- Kapatılan modların blok/eşya/varlık kayıtları silinmez, ancak yeniden başlatmaya kadar kullanılmaz.
- `-Dpulse.switchOffOnLeave=true` ayrılır ayrılmaz modları kapatır; `-Dpulse.neverSwitchOff=true` her şeyi açık tutar.
- Forge/NeoForge kapsanmıyor; desteklemek ayrı bir yükleyici arka ucu gerektirir, küçük bir ekleme değildir.

## İngilizce sayfalar

- [Home](Home)
- [Installing Pulse](Installing-Pulse)
- [Running a Server](Running-a-Server)
- [How It Works](How-It-Works)
- [Security and Consent](Security-and-Consent)
- [Compatibility](Compatibility)
- [Troubleshooting](Troubleshooting)
- [Building from Source](Building-from-Source)
- [FAQ](FAQ)

Bu sayfa kısa bir genel bakıştır; ayrıntılı bilgi İngilizce sayfalardadır.
