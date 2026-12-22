<h1 align="center">📡 Hotspot TTL</h1>

<p align="center">
  Telefon hotspot'una bağlıyken bilgisayar trafiğini telefonun kendi trafiği gibi gösteren tek tıklık uygulama. macOS, Windows, Linux (Ubuntu) ve Android sürümleri var.
</p>

<p align="center">
  <img alt="macOS 13+" src="https://img.shields.io/badge/macOS-13%2B-black?logo=apple">
  <img alt="Windows 10+" src="https://img.shields.io/badge/Windows-10%2B-0078D4?logo=windows">
  <img alt="Ubuntu 24.04" src="https://img.shields.io/badge/Ubuntu-24.04-E95420?logo=ubuntu&logoColor=white">
  <img alt="Android 8+" src="https://img.shields.io/badge/Android-8%2B-3DDC84?logo=android&logoColor=white">
  <img alt="Swift" src="https://img.shields.io/badge/Swift-SwiftUI-F05138?logo=swift&logoColor=white">
  <img alt="Bağımlılık yok" src="https://img.shields.io/badge/ba%C4%9F%C4%B1ml%C4%B1l%C4%B1k-yok-brightgreen">
</p>

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/panel-off-dark.png">
    <img alt="Panel: kapalı" src="docs/panel-off-light.png" width="300">
  </picture>
  &nbsp;&nbsp;
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/panel-on-dark.png">
    <img alt="Panel: açık" src="docs/panel-on-light.png" width="300">
  </picture>
</p>

---

## İçindekiler

- [Sorun](#sorun)
- [Çözüm: Aç düğmesi ne yapıyor?](#çözüm-aç-düğmesi-ne-yapıyor)
- [Kurulum](#kurulum)
- [Kullanım](#kullanım)
- [Tanı aracı](#tanı-aracı)
- [Windows sürümü](#windows-sürümü)
- [Linux (Ubuntu) sürümü](#linux-ubuntu-sürümü)
- [Android sürümü](#android-sürümü)
- [Nasıl bulundu?](#nasıl-bulundu)
- [Proje yapısı](#proje-yapısı)
- [Sınırlar](#sınırlar)
- [Lisans](#lisans)

## Sorun

Her IP paketinde bir **TTL** (Time To Live) sayacı vardır. Paket bir yönlendiriciden geçtiğinde bu sayı 1 azalır. Telefonlar paketleri `TTL=64` ile gönderir. Hotspot'a bağlı bir bilgisayar da 64 ile gönderir, ama telefon bu paketleri yönlendirirken sayı 1 azalır. Operatör böylece iki farklı değer görür:

```mermaid
flowchart LR
    subgraph T[" "]
        direction LR
        P1["📱 Telefonun kendi trafiği<br/>TTL 64"] -->|"değişmeden"| O1["🏢 Operatör<br/>görür: 64 ✅"]
    end
    subgraph H[" "]
        direction LR
        M1["💻 Mac<br/>TTL 64"] -->|"hotspot"| P2["📱 Telefon<br/>−1"] --> O2["🏢 Operatör<br/>görür: 63 ❌ hotspot!"]
    end
```

Operatör `63` gördüğü bağlantıları hotspot sayıp engelleyebilir. Bu durumda ping ve DNS çalışır ama web sayfaları açılmaz.

Mac paketleri **65** ile gönderirse telefondan çıkışta değer 64 olur ve trafik telefonun kendi trafiğinden ayırt edilemez:

```mermaid
flowchart LR
    M["💻 Mac<br/>TTL 65"] -->|"hotspot"| P["📱 Telefon<br/>−1"] --> O["🏢 Operatör<br/>görür: 64 ✅"]
```

## Çözüm: Aç düğmesi ne yapıyor?

Linux'ta bunun için tek bir `sysctl` ayarı yetiyor:

```ini
net.ipv4.ip_default_ttl=65
net.ipv6.conf.all.hop_limit=65
```

**macOS'ta tek ayar yetmiyor.** Farklı uygulamalar paketleri farklı yollardan oluşturuyor ve her yol ayrı bir düzeltme gerektiriyor:

```mermaid
flowchart TB
    subgraph Apps["Uygulamalar"]
        A1["Brave · Chrome · curl<br/><sub>BSD soketleri</sub>"]
        A2["Safari · App Store · Mail<br/><sub>Network.framework</sub>"]
    end

    A1 --> K["Çekirdek TCP/IP<br/>sysctl net.inet.ip.ttl=65 ①"]
    A2 --> U["Kullanıcı alanı ağ yığını<br/><sub>sysctl TTL'ini <b>yok sayar</b></sub>"]

    K --> V4{"IPv4 mü<br/>IPv6 mı?"}
    U --> V4

    V4 -->|IPv4| PF["pf: scrub out on en0 min-ttl 65 ②<br/><sub>her paketi en az 65'e zorlar</sub>"]
    V4 -->|IPv6| X["❌ Arayüz hop limit'i açılışta 64'e sabit<br/>ndp -i en0 → curhlim=64"]
    X -.->|"③ Wi-Fi IPv6 kapatılır"| PF

    PF --> WIFI["📶 Wi-Fi → 📱 Telefon → 🏢 Operatör<br/><b>TTL 64 ✅</b>"]
```

| # | Adım | Komut | Neden gerekli |
|:-:|------|-------|---------------|
| ① | Çekirdek TTL | `sysctl -w net.inet.ip.ttl=65 net.inet6.ip6.hlim=65` | Brave, Chrome, curl gibi klasik soket kullanan uygulamalar için |
| ② | pf kuralı | `scrub out on en0 all min-ttl 65` | Safari ve Network.framework kullanan uygulamalar paketleri kullanıcı alanında oluşturuyor ve `sysctl` değerini kullanmıyor |
| ③ | IPv6 kapatma | `networksetup -setv6off Wi-Fi` | macOS IPv6 bağlantılarında arayüzün açılışta sabitlenen hop limit'ini (64) kullanıyor, bu değer sonradan değiştirilemiyor |

**Kapat** düğmesi üç adımı da geri alır: TTL 64'e döner, pf anchor'ı (`com.apple/250.HotspotTTL`) temizlenir, IPv6 "Otomatik"e döner. Sistemin kendi pf kurallarına dokunulmaz.

## Kurulum

Gereksinimler: **macOS 13+** ve **Xcode Command Line Tools**. Xcode'un kendisine gerek yok.

```bash
xcode-select --install                      # yoksa
git clone https://github.com/SerhanEnsar/HotspotTTL.git
cd HotspotTTL
./build.sh --install                        # derler ve /Applications'a kopyalar
open /Applications/HotspotTTL.app
```

`./build.sh` tek başına çalıştırılırsa sadece proje klasöründe `HotspotTTL.app` oluşturur.

> Açılışta kendiliğinden başlasın istersen: **Sistem Ayarları → Genel → Giriş Öğeleri** bölümüne `HotspotTTL.app`'i ekle.

## Kullanım

1. Telefonun hotspot'una bağlan.
2. Menü çubuğundaki **📡 anten** ikonuna tıkla ve **Aç**'a bas. macOS yönetici şifresini ya da Touch ID'yi ister.
3. Safari açıksa **⌘Q** ile kapatıp yeniden aç, çünkü ağ değişikliğini fark etmesi gerekiyor.
4. Hotspot'tan ayrılınca **Kapat**'a bas. Yoksa diğer Wi-Fi ağlarında IPv6 kapalı kalır.

| Durum | Menü çubuğu ikonu |
|-------|-------------------|
| Kapalı | `antenna.radiowaves.left.and.right.slash` |
| Açık | `antenna.radiowaves.left.and.right` |

> Ayarlar **kalıcı değildir**. Mac yeniden başlayınca hepsi varsayılana döner. Bu bilerek böyle yapıldı: hotspot kullanmadığın zamanlarda sistem normal çalışır.

## Tanı aracı

Hotspot'ta internet yokken yardım istemek zordur. **Tanı Çalıştır** düğmesi internete ihtiyaç duymadan bir rapor hazırlar ve `~/Desktop/HotspotTTL-rapor-<tarih>.txt` dosyasına yazar. Terminalden `./diagnose.sh` ile de çalıştırılabilir. Yaklaşık 1 dakika sürer.

| Bölüm | Neyi gösterir |
|-------|---------------|
| TTL | `sysctl` değerleri, arayüz `curhlim`, Wi-Fi IPv6 durumu |
| Network.framework testi | Safari'nin kullandığı yığın bağlantı kurabiliyor mu |
| Ağ / DHCP | Ağ geçidi, telefon türü (ör. `ANDROID_METERED`) |
| Ping / Traceroute | Bağlantı IP seviyesinde var mı, nerede kesiliyor |
| DNS | Sistem DNS'i ve `1.1.1.1` ayrı ayrı |
| HTTP / HTTPS | Google, YouTube, GitHub; IPv4 ve IPv6 zorlanarak ayrı ayrı |
| Claude / UDP | claude.ai, API ve QUIC yolu |
| Hız | 2 MB kısa test ve 20 saniyelik kesintisiz indirme (geç devreye giren engeli yakalar) |

**İpucu:** Biri mod **kapalıyken**, biri **açıkken** olmak üzere iki rapor al ve karşılaştır.

## Windows sürümü

<p align="center">
  <img alt="Windows: kapalı" src="docs/windows-off.png" width="300">
  &nbsp;&nbsp;
  <img alt="Windows: açık" src="docs/windows-on.png" width="300">
</p>

Bildirim alanında (saatin yanında) duran bir uygulama. **Windows 10 / 11**, ek kurulum gerekmez (.NET Framework 4.8 sistemde hazır).

Windows'ta iş macOS'tan kolay: Edge, Chrome, Store dahil bütün uygulamalar çekirdeğin TCP/IP yığınını kullanıyor, kullanıcı alanında paket üreten ayrı bir yığın yok. **Aç** düğmesi şunları yapar:

| # | Komut | Neden |
|:-:|-------|-------|
| ① | `netsh interface ipv4/ipv6 set global defaultcurhoplimit=65 store=active` | Global varsayılan TTL / hop limit (Windows'ta normalde 128) |
| ② | `netsh interface ipv4/ipv6 set interface <n> currenthoplimit=65 store=active` | Arayüz başına değer. IPv6'da telefonun Router Advertisement'ı bunu 64'e çekip global ayarı ezebiliyor |

- **IPv6 kapatılmıyor**, hop limit 65 ile çalışıyor.
- Mod açıkken ağ değişince (yeni Wi-Fi, IPv6 RA) ve 30 saniyede bir arayüz değerleri kontrol edilip yeniden 65 yazılıyor.
- `store=active` sayesinde ayarlar **kalıcı değil**, yeniden başlatınca sıfırlanıyor. **Kapat** ve **Çıkış** eski değerleri geri yükler (açmadan önceki değerler `%ProgramData%\HotspotTTL\backup.txt` dosyasında tutulur).
- Değerler PowerShell `Get-NetIPv4Protocol` / `Get-NetIPInterface` ile okunuyor; netsh çıktısı Windows diline göre değiştiği için ayrıştırılmıyor.
- **Tanı Çalıştır** macOS'takiyle aynı bölümleri içeren raporu `Masaüstü\HotspotTTL-rapor-<tarih>.txt` dosyasına yazar.
- Yönetici yetkisi gerekiyor: uygulama açılırken bir kez UAC penceresi çıkar.

Komut satırından da kullanılabilir: `HotspotTTL.exe --status | --on | --off`.

GitHub Actions her değişiklikte uygulamayı Windows'ta derleyip uçtan uca test ediyor: `pktmon` ile paket yakalayıp mod açıkken giden bütün paketlerin TTL'inin 65, kapattıktan sonra eski değerinde olduğunu doğruluyor ([`.github/workflows/windows.yml`](.github/workflows/windows.yml)).

**Derleme** (Windows, macOS ya da Linux'ta .NET SDK 8+ ile):

```bash
dotnet build windows/HotspotTTL.csproj -c Release
# çıktı: windows/bin/Release/net48/HotspotTTL.exe
```

## Linux (Ubuntu) sürümü

Pencereli arayüz ve komut satırı. **Ubuntu / Debian**, Python 3 ile (ek paket gerekmez, `python3-tk` ve `iptables` paketle birlikte kurulur).

Linux'ta çekirdeğin TTL ayarı tek başına yetiyor, ama IPv6 Router Advertisement hop limit'i 64'e çekebiliyor. Bu yüzden iki katman birden kullanılıyor:

| # | Komut | Neden |
|:-:|-------|-------|
| ① | `sysctl net.ipv4.ip_default_ttl=65`, `net.ipv6.conf.{all,default}.hop_limit=65` | Yerel soketlerin varsayılan değeri |
| ② | `iptables -t mangle -A POSTROUTING ! -o lo -j TTL --ttl-set 65` ve `ip6tables ... -j HL --hl-set 65` | Loopback dışındaki her giden paketin TTL / hop limit'ini zorlar. Uygulama kendi TTL'ini ayarlasa da, RA'dan gelen değer olsa da son söz bu kuralda |

- **IPv6 kapatılmıyor**, hop limit 65 ile çalışıyor.
- Yönetici yetkisi için **pkexec** kullanılır; her Aç/Kapat'ta Ubuntu'nun şifre penceresi çıkar.
- Ayarlar **kalıcı değil**, yeniden başlatınca sıfırlanıyor. **Kapat** eski sysctl değerlerini `/var/lib/hotspot-ttl/state.json` dosyasından geri yükler ve kuralları siler.

**Kurulum** (`.deb` [Releases](https://github.com/SerhanEnsar/HotspotTTL/releases) sayfasında):

```bash
sudo apt install ./hotspot-ttl_1.2_all.deb
hotspot-ttl            # pencereyi açar; uygulama menüsünde de "Hotspot TTL" olarak çıkar
```

Komut satırından:

```bash
hotspot-ttl --status          # durum (root gerekmez)
sudo hotspot-ttl --on         # aç
sudo hotspot-ttl --off        # kapat
hotspot-ttl --dry-run --on    # hiçbir şey değiştirmeden çalıştırılacak komutları yaz
```

**Derleme:** `.deb` paketini Ubuntu'da `linux/build-deb.sh 1.2` ile üretebilirsin. Birim testleri: `python3 -m unittest discover -s linux -p 'test_*.py'`.

GitHub Actions her değişiklikte paketi kurup gerçek bir Ubuntu makinesinde test ediyor: `tcpdump` ile 443 portuna giden SYN paketlerinin açıkken TTL'inin 65, kapattıktan sonra eski değerinde olduğunu doğruluyor ([`.github/workflows/linux.yml`](.github/workflows/linux.yml)).

**Sınırlar:** Pencere `pkexec` ile yetki ister, bu yüzden Wayland/X11 oturumu gerektirir. Hotspot'u bir Ubuntu makinesi kendisi yönlendiriyorsa (paylaşım yapan bilgisayar) bu uygulama işe yaramaz; bu uygulama hotspot'a bağlanan makine içindir.

## Android sürümü

Başka bir telefonun hotspot'una bağlanan Android cihaz için. **Root gerekmez.**

Android'de uygulamalar sistemin TTL ayarına dokunamıyor, ama kendi açtıkları soketlerin TTL'ini değiştirebiliyor. Uygulama bu yüzden cihazın içinde yerel bir VPN kuruyor. Trafik hiçbir sunucuya gitmiyor:

```mermaid
flowchart LR
    A["📱 Uygulamalar<br/>TTL 64"] --> T["tun0<br/><sub>yerel VPN</sub>"]
    T --> S["HotspotTTL<br/><sub>TCP/UDP'yi sonlandırır</sub>"]
    S -->|"yeni soket<br/>IP_TTL=65"| W["📶 Wi-Fi → 📱 Hotspot<br/>−1"] --> O["🏢 Operatör<br/>görür: 64 ✅"]
```

- **TCP:** Uygulamanın bağlantısı kullanıcı alanında karşılanır, hedefe `IP_TTL` / `IPV6_UNICAST_HOPS` = 65 ayarlı yeni bir soketle bağlanılır ve veri iki yöne aktarılır.
- **UDP** (DNS, QUIC): her akış için TTL 65'li bağlı bir soket açılır. VPN'in sanal DNS adresine (`10.215.173.2`) giden sorgular Wi-Fi'ın DNS sunucusuna yönlendirilir.
- **IPv6** kapatılmıyor, hop limit 65 ile çalışıyor.
- Uygulamanın kendi soketleri VPN'in dışında tutuluyor (`addDisallowedApplication`), böylece döngü oluşmuyor.
- Ekranda bağlantı ve bayt sayaçları ile **Test Et** düğmesi var. Hızlı ayarlara **Hotspot TTL** kutucuğu eklenebiliyor. Android ayarlarından "Her zaman açık VPN" olarak da seçilebiliyor.

### Paylaşım modu: hotspot'a iPhone / iPad bağlanıyorsa

iOS'ta bütün cihazın TTL'ini değiştirmek mümkün olmadığı için iş, hotspot'u **paylaşan** Android telefona yaptırılır. Uygulamadaki **Paylaşan** sekmesi telefonda bir HTTP proxy açar. Hedefe bağlanan artık telefonun kendisi olduğundan paketler yönlendirilmez ve TTL azalmaz:

```mermaid
flowchart LR
    I["📱 iPhone<br/><sub>Wi-Fi proxy ayarı</sub>"] -->|"hotspot"| P["📱 Android<br/><sub>proxy, yeni bağlantı</sub><br/>TTL 64"] --> O["🏢 Operatör<br/>görür: 64 ✅"]
```

1. Android telefonda hotspot'u aç, uygulamada **Paylaşan → Paylaşımı Aç**'a bas.
2. iPhone'da **Ayarlar → Wi-Fi → (i) → Proxy'yi Ayarla → Elle** bölümüne ekrandaki sunucu adresini ve `8080` portunu yaz.
3. Denemek için Safari'de `http://<sunucu>:8080` adresini aç; "proxy çalışıyor" yazısı görünmeli.

- iPhone'a uygulama kurmak gerekmez. Proxy ayarı olan her cihazla (Mac, konsol, TV) kullanılabilir.
- Yalnızca hotspot'tan gelen bağlantılar kabul edilir; hücresel ağdan ya da telefonun bağlı olduğu Wi-Fi'dan erişilemez. Telefonun kendi içindeki servislere (localhost) bağlanmaya izin verilmez.
- **Sınırlar:** Sistem proxy ayarını kullanmayan uygulamalar (bazı oyunlar, sesli/görüntülü aramalar) bu yoldan geçmez. Hotspot kapatılıp açılınca sunucu adresi değişebilir. Paylaşım kapalıyken iPhone'daki proxy ayarı da kapatılmalıdır.

**Derleme ve kurulum** (Android Studio ya da Android SDK + JDK 17+):

```bash
cd android
./gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest      # proxy testleri (telefon gerekmez)
```

APK'yı telefona başka bir yoldan da atıp kurabilirsin (bilinmeyen kaynaklara izin vermek gerekir).

**Sınırlar:** Ping (ICMP) VPN'den geçmez. Her bağlantı telefonun içinde yeniden kurulduğu için biraz ek işlemci yükü var.

## Nasıl bulundu?

Uygulama, gerçek bir Vodafone hattında ve Samsung Android hotspot'unda tanı raporlarıyla adım adım geliştirildi:

```mermaid
timeline
    title Hata ayıklama süreci
    TTL 64 : Ping ve DNS çalışıyor : Bütün TCP bağlantıları zaman aşımına düşüyor
           : Operatör TTL engeli doğrulandı
    sysctl TTL 65 : IPv4 siteleri açıldı
                  : IPv6 siteleri (Google, YouTube) hâlâ kapalı
                  : curhlim=64 tespit edildi
    + IPv6 kapalı : curl ile her şey çalışıyor, 50 MB indirme tamam
                  : Brave açılıyor, Safari açılmıyor
    + pf min-ttl : URLSession testi önce zaman aşımı, sonra 200
                 : Safari dahil hepsi çalışıyor ✅
```

## Proje yapısı

```
HotspotTTL/
├── Sources/main.swift   # SwiftUI MenuBarExtra: panel, sysctl/pf/networksetup çağrıları
├── Info.plist           # LSUIElement: Dock'ta görünmez
├── build.sh             # swiftc ile derleme ve ad-hoc imzalama (Xcode projesi yok)
├── diagnose.sh          # internet gerektirmeyen tanı raporu
├── Tools/
│   ├── render.swift     # README ekran görüntülerini üretir
│   └── render.sh
├── docs/                # panel görselleri (açık/koyu tema)
├── windows/             # Windows uygulaması (C# WinForms, .NET Framework 4.8)
│   ├── Ttl.cs           # netsh / PowerShell ile TTL okuma-yazma, yedekleme
│   ├── Tray.cs          # bildirim alanı ikonu ve panel
│   ├── Program.cs       # giriş noktası, komut satırı (--status/--on/--off)
│   ├── diagnose.ps1     # tanı raporu
│   └── icon.py          # ikonları üretir
└── android/             # Android uygulaması (Kotlin, bağımlılık yok)
    └── app/src/main/java/com/serhanensar/hotspotttl/
        ├── TtlVpnService.kt      # VPN kurulumu, TUN okuma, akış tablosu
        ├── TcpSession.kt         # kullanıcı alanı TCP ⇄ TTL 65 soket
        ├── UdpSession.kt         # UDP/DNS aktarımı
        ├── Packet.kt             # IPv4/IPv6 + TCP/UDP ayrıştırma, checksum
        ├── TtlSocket.kt          # TTL 65 soket açma
        ├── SelfTest.kt           # Test Et düğmesi
        ├── ProxyServer.kt        # paylaşım modu: HTTP proxy
        ├── ProxyService.kt       # paylaşım modu: ön plan servisi, hotspot adresi
        ├── MainActivity.kt       # ekran
        └── ToggleTileService.kt  # hızlı ayar kutucuğu
```

- **Tek dosya, bağımlılık yok.** `swiftc` ile doğrudan derleniyor.
- **Yetki:** root yetkisiyle çalışan ayrı bir yardımcı süreç ya da daemon yok. Her değişiklikte `NSAppleScript` üzerinden `do shell script … with administrator privileges` çağrılıyor ve macOS kendi şifre penceresini gösteriyor.
- **Okuma** (`sysctl -n`, `networksetup -getinfo`) yetki istemiyor. Panel her açıldığında durumu yeniliyor.

README görsellerini yeniden üretmek için:

```bash
./Tools/render.sh
```

## Sınırlar

- **TTL tek tespit yöntemi değildir.** Operatör trafiğin içeriğine de bakabilir (DPI): işletim sistemi güncelleme sunucuları, User-Agent vb.
- **Ayrı hotspot APN'i:** operatör hotspot trafiğini farklı bir APN'den geçiriyorsa bu ayarlar işe yaramaz.
- **Sadece Wi-Fi (`en0`, macOS):** USB ya da Bluetooth ile paylaşım için pf kuralında arayüz adı değiştirilmeli. Windows'ta bütün arayüzlere uygulanır.
- **Windows'ta sanal makineler** (Hyper-V, WSL): NAT ile yönlendirilen paketlerin TTL'i ayrıca 1 azalır; bu trafik için ayar işe yaramayabilir.
- **IPv6** mod açıkken tamamen kapalıdır, bütün trafik IPv4'ten gider.
- Hat tarifenizin hotspot koşullarını kontrol edin. Kullanım sorumluluğu size aittir.

## Lisans

[Apache Lisansı 2.0](LICENSE). Telif: 2026 SerhanEnsar (bkz. [NOTICE](NOTICE)).
