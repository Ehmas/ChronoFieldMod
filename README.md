# ChronoField — Minecraft 26.4 (Fabric)

**ChronoField**, Minecraft dünyasının belirli bölgelerinde yerel zaman alanları (küre veya özel kutu) oluşturmanı sağlayan bir **Fabric** modudur. Zamanı yavaşlatabilir, hızlandırabilir, tamamen dondurabilir, patlamaları ve olayları nedensellik kurallarıyla geri sarabilir, donmuş mermileri şarj edip yönlendirebilir ve zaman döngüsü hayaletleri (Chrono-Echo) oluşturabilirsin.

> **Sürüm & Gereksinimler**
> - **Minecraft:** `26.4` (unobfuscated)
> - **Mod Loader:** Fabric Loader `>= 0.20.1`
> - **Gerekli Mod:** Fabric API (`0.169.3+26.4` veya uyumlu sürüm)
> - **Java:** JDK `25+`
> - **Dil Desteği:** Türkçe (`tr_tr`) ve İngilizce (`en_us`)
> - **Sahipler:** PavahGit, Claude, Gemini

---

## İçindekiler

1. [Temel Özellikler](#temel-özellikler)
2. [Bloklar, Eşyalar ve Üretim Tarifleri](#bloklar-eşyalar-ve-üretim-tarifleri)
3. [Zaman Çapası (Chrono Anchor) Menü Rehberi](#zaman-çapası-chrono-anchor-menü-rehberi)
4. [Faz Kumpası (Phase Caliper) Kullanım Rehberi](#faz-kumpası-phase-caliper-kullanım-rehberi)
5. [Kinetik Depolama ve Toplu Mermi Yönlendirme](#kinetik-depolama-ve-toplu-mermi-yönlendirme)
6. [Anchor Hedef Filtresi](#anchor-hedef-filtresi)
7. [Senkronize Anchor Zinciri (Chrono-Link)](#senkronize-anchor-zinciri-chrono-link)
8. [Zaman Küresi (Chrono Orb) ve Hayatta Kalma Enerjisi](#zaman-küresi-chrono-orb-ve-hayatta-kalma-enerjisi)
9. [Zaman Aletleri: Kum Saati, Yaşlandırma Asası, Kronoklu Ok](#zaman-aletleri)
10. [Zaman Blokları: Kronokayıtçı, Zamansal Sensör](#zaman-blokları)
11. [Zaman Büyüleri ve Mermi Aletleri](#zaman-büyüleri-ve-mermi-aletleri)
12. [Survival: Kronofaj, Başarımlar ve Rehber](#survival-kronofaj-başarımlar-ve-rehber)
13. [Komut Referansı (`/chronofield`)](#komut-referansı-chronofield)
14. [Yapılandırma (`config/chronofield.json`)](#yapılandırma-configchronofieldjson)
15. [Kaynak Koddan Derleme ve Kurulum](#kaynak-koddan-derleme-ve-kurulum)
16. [Özgür Kullanım](#özgür-kullanım)

---

## Temel Özellikler

- **4 Zaman Modu:**
  - **Dilation (`0.05x – 4.0x`):** Bölge içindeki mobları, mermileri, blok tick'lerini, redstone devrelerini, fırınları, ekinleri, sıvıları ve partikülleri akıcı şekilde yavaşlatır veya hızlandırır.
  - **Stasis (`0.0x`):** Alan içindeki her şeyi olduğu yerde tamamen dondurur; oklar, eşyalar, TNT ve düşen bloklar havada asılı kalır, Stasis kapandığında eski momentumlarıyla devam eder.
  - **Causal Rewind (`-0.5x – -2.0x`):** Çapa konulduktan sonra gerçekleşen blok değişikliklerini, patlama kraterlerini, ölen mobları ve mermi yörüngelerini zaman içinde geri sarar. Çıkış noktasına dönen oklar/mermiler temizce yok olur; anti-dupe defteri (Causality Ledger) sayesinde eşya çoğaltma engellenir.
  - **Chrono-Echo Loop (`1 – 4` Hayalet):** Belirlenen süre boyunca yaptığın hareketleri ve etkileşimleri kaydeder; kayıt tekrar oynatılırken üstüne yeni kayıt (`+Rec`) alarak aynı anda 4'e kadar farklı renkli hayalet katmanı oluşturabilirsin.
- **Donan Patlamalar:** Stasis içinde başlayan patlama bütünüyle bekler. Alanın kenarındaki patlama dışarıda olur, alanın içine düşen payı (bloklar ve canlılar) zaman orada yeniden akınca patlar. Alan başına en fazla 64 patlama bekletilir; bekleyenler bellekte tutulur, sunucu kapanırsa unutulur.
- **Donan Sıvılar:** Stasis'teki su ve lav cam gibi katılaşır: üstüne inen her şey yüzeyinde durur, lav gölünün üstünden yanmadan yürüyebilirsin. Zaten içinde olan yüzmeye devam eder ve yukarı çıkabilir, kimse içeride hapsolmaz. Zaman yeniden akınca yine sıvıdır. Yavaşlatılmış (Dilation) sıvılar taşımaz.
- **Patlamada Otomatik Geri Sarma (`Auto-Boom`):** Opsiyonel olarak açıldığında, alan içinde TNT/Creeper patlaması olursa ~2 saniye sonra alanı otomatik geri sararak yapıyı onarır.
- **Kinetik Depolama (Yalnızca Mermiler):** Stasis'te donmuş oklara ve mermilere sol tıkla vurarak kinetik enerji biriktir (en fazla 5 şarj); Stasis kapandığında yüksek hız ve kritik hasarla fırlarlar. Moblara uygulanmaz.
- **Tekil & Toplu Mermi Yönlendirme:** Faz Kumpası ile donmuş tek bir oku veya 12 blok içindeki tüm donmuş mermileri aynı anda nişan aldığın hedefe çevir.
- **Anchor Hedef Filtresi:** Varsayılan olarak her şeyi etkiler (`All`); istersen arama destekli mob listesinden belirli mobları ekleyip çıkarabilir (`Only` / `Excl`) veya yalnızca düşman/mermi hedefleyebilirsin (`Host`).
- **Senkronize Anchor Zinciri:** Birden fazla Zaman Çapasını birbirine bağlayıp tek merkezden kontrol et (Mod, Aktif/Pasif, Stasis, Rewind, Geçmiş Temizleme ve Analog Redstone senkronizasyonu).
- **Patlamaya Tam Dayanıklı Çapa:** Zaman Çapası TNT, Creeper, Wither, Ender Dragon ve pistonlardan etkilenmez; yalnızca oyuncu tarafından kırılabilir.
- **Loop sonrası gerçek dünya:** Normal Loop oynatımı durdurulduğunda (veya alan kapandığında) dünya, oynatımdan önceki gerçek hâline döner; böylece eşya kopyalanamaz.
- **Akıllı Menü Deneyimi:** Anchor menüsündeyken tek oyunculuda oyun durur; yaptığın değişiklikler **`Done`** tuşuna basana kadar uygulanmaz (`Cancel` veya `ESC` ile iptal edilir).
- **Sınır Görünürlüğü:** Her alan için sınırı `Full` (tam efekt), `Line` (sadece çerçeve) veya `Off` (tamamen görünmez) olarak ayarlayabilirsin.
- **Düşük Yük Mimarisi:** Chunk bazlı uzamsal indeksleme (`ChunkFieldIndex`) sayesinde alan olmayan chunk'larda O(1) hızlı çıkış yapar; alan başına TPS bütçesi koruması içerir.

---

## Bloklar, Eşyalar ve Üretim Tarifleri

### 1. Zaman Çapası (`Chrono Anchor`)
Zaman alanını oluşturan ve yöneten ana bloktur. Patlamalara, Wither'a, Ender Dragon'a ve pistonlara karşı tamamen bağışıklıdır.

| Sol | Orta | Sağ |
|---|---|---|
| Amethyst Shard | Clock | Amethyst Shard |
| Redstone Block | Echo Shard | Redstone Block |
| Iron Ingot | Quartz Block | Iron Ingot |

### 2. Zamansal Kapasitör (`Temporal Capacitor`)
Hayatta Kalma (Survival) modunda bitişiğindeki Zaman Çapasına **Temporal Flux** enerjisi sağlar. Zamanla pasif olarak şarj olur; yanına Redstone sinyali vererek veya sağ tıklayıp XP aktararak daha hızlı doldurabilirsin.

| Sol | Orta | Sağ |
|---|---|---|
| Copper Ingot | Nether Quartz | Copper Ingot |
| Amethyst Shard | Block of Amethyst | Amethyst Shard |
| Copper Ingot | Redstone Block | Copper Ingot |

### 3. Faz Kumpası (`Phase Caliper`)
Kutu alanı çizme, Anchor zinciri bağlama, canlı HUD telemetrisi, tekil dondurma ve tekil/toplu mermi yönlendirme aletidir.

| Sol | Orta | Sağ |
|---|---|---|
| *(boş)* | Amethyst Shard | *(boş)* |
| *(boş)* | Compass | *(boş)* |
| Copper Ingot | *(boş)* | Redstone Dust |

### 4. Zaman Küresi (`Chrono Orb`) — *(4 adet üretir)*
Fırlatıldığında çarptığı yerde geçici bir cep zaman alanı açar (Rewind kaydı tutmadığı için ekstra bellek/CPU yükü oluşturmaz).

| Sol | Orta | Sağ |
|---|---|---|
| *(boş)* | Glass | *(boş)* |
| Amethyst Shard | Ender Pearl | Amethyst Shard |
| *(boş)* | Glass | *(boş)* |

---

## Zaman Çapası (Chrono Anchor) Menü Rehberi

Bir Zaman Çapasına **Sağ Tık** yaptığında yapılandırma ekranı açılır. Tek oyunculu oyunda ekran açıkken **oyun otomatik duraklatılır** ve yaptığın tüm değişiklikler **`Done`** tuşuna basana kadar taslak olarak bekler.

| Ayar / Buton | Açıklama |
|---|---|
| **`Status: ON / OFF`** | Alanı açar veya kapatır. |
| **`Mode: DILATION / STASIS / LOOP`** | Ana çalışma modunu değiştirir. |
| **`Prio: -1 .. +5`** | Üst üste binen alanlarda öncelik sırasını belirler. |
| **`Sphere / Box`** | Alan şeklini küre veya kutu olarak seçer. *(Faz Kumpası ile özel dikdörtgen kutu da atanabilir.)* |
| **`Border: Full / Line / Off`** | Alan sınırının 3B görünürlüğünü belirler (`Full`: tam kubbe/kutu, `Line`: sade tel kafes, `Off`: tamamen gizli). |
| **`-` / `Radius` / `+`** | Alan yarıçapını ayarlar (Survival: `2–16`, Creative: `2–64`). |
| **`<` / `Speed` / `>`** | `DILATION` modunda zaman hızını seçer (`0.05x`, `0.10x`, `0.25x`, `0.50x`, `1.00x`, `2.00x`, `3.00x`, `4.00x`). |
| **`Redstone`** | Redstone davranışını seçer: `Ignore` (yok say), `Toggle` (sinyalle aç/kapa), `Analog` (sinyal gücüne göre `0.05x–4.0x` hız), `Rewind Pulse` (sinyal geldiğinde geri sar). |
| **`Ex: List / All / None`** | Oyuncu muafiyet kuralı (`List`: sadece listedeki oyuncular, `All`: tüm oyuncular muaf, `None`: kimse muaf değil). |
| **`Self: YES / NO`** | Kendini alanın muafiyet listesine ekler veya çıkarır. |
| **`Filter: All / Only / Excl / Host`** | Hedef mob/blok filtresi modunu değiştirir. |
| **`Mobs(N)`** | Aramalı ve sayfalı **Hedef Filtresi** penceresini açar (mob ekleme/çıkarma). |
| **`RewMax: 15s..180s`** | Bu Anchor'ın tutacağı maksimum Rewind geçmiş penceresini belirler *(Anchor konulmadan önceki süreyi kapsamaz)*. |
| **`Spd: -0.5x .. -2.0x`** | Geri sarma oynatma hızını belirler. |
| **`Auto-Boom: ON / OFF`** | Açıkken alan içinde patlama algılanırsa ~2 saniye sonra otomatik geri sarma tetikler. |
| **`Rewind (Xs / Ys)`** | Kayıtlı geçmişi anında geri sarmaya başlar ve menüyü kapatır. |
| **`Clear History`** | Mevcut Rewind geçmişini sıfırlayıp yeni bir kayıt noktası (checkpoint) oluşturur (`Done` ile uygulanır). |
| **`Loop: 5s..30s`** | Chrono-Echo döngü uzunluğunu seçer. |
| **`Echoes: X/Y`** | Aynı anda kayıt/oynatım yapılacak maksimum Echo hayaleti sayısını (`1–4`) seçer. |
| **`Rec` / `+Rec` / `Play` / `Stop`** | Döngü kaydını başlatır (oynatırken `+Rec` yeni katman ekler), oynatır veya durdurur. |
| **`Done` / `Cancel`** | **`Done`** tüm değişiklikleri uygular ve çıkar. **`Cancel`** (veya `ESC`) değişiklikleri kaydetmeden çıkar. |

---

## Faz Kumpası (Phase Caliper) Kullanım Rehberi

| İşlem | Nasıl Yapılır? | Ne İşe Yarar? |
|---|---|---|
| **Canlı Telemetri HUD** | Ana elde veya sol elde (`offhand`) tut | Yakındaki alanın modunu, hızını, Flux değerini, Rewind doluluğunu, Loop katmanlarını, Filtre durumunu, TPS yükünü (`ms/t`) ve baktığın mobun zaman durumunu gösterir. |
| **Kutu Alan (Box) Seçimi** | 1. köşe bloğa **Sağ Tık** → 2. köşe bloğa **Eğil + Sağ Tık** → Anchor'a **Sağ Tık** | Anchor'a tam seçtiğin dikdörtgen prizma sınırlarını uygular. Kumpas elindeyken seçili kutu 3B çizgilerle görünür. |
| **Chrono-Link (Anchor Zinciri)** | Ana Anchor'a **Eğil + Sağ Tık** → Takipçi Anchor'a **Eğil + Sağ Tık** | İki Anchor'ı senkronize zincire bağlar. Kumpas elindeyken bağlı Anchor'lar arasında 3B ışın görünür. Bağlantıyı kaldırmak için aynı Anchor'a tekrar **Eğil + Sağ Tık** yap. |
| **Tekil Varlık Stasis (5 sn)** | Bir moba veya uçan mermiye **Sağ Tık** | Anchor kurmadan sadece o varlığı 5 saniyeliğine dondurur. |
| **Tekil Mermi Yönlendirme** | Stasis'te donmuş tek bir oka/mermiye (6 blok içinden) nişan alıp **Sağ Tık** | Sadece o merminin yönünü baktığın doğrultuya çevirir. |
| **Toplu Mermi Yönlendirme** | Yakında donmuş mermiler varken havaya **Eğil + Sağ Tık** | 12 blok içindeki tüm donmuş mermileri nişan aldığın noktaya veya moba (48 blok menzil) çevirir. |
| **Seçim / Bağlantı Temizleme** | Yakında donmuş mermi yokken havaya **Eğil + Sağ Tık** | Hafızadaki Köşe 1 / Köşe 2 ve Chrono-Link seçimini temizler. |
| **Anchor Menüsü Açma** | Köşe seçimi yokken Anchor'a **Sağ Tık** | Doğrudan Zaman Çapası menüsünü açar. |

---

## Cep Saati (`Pocket Watch`)

**Sağ Tık:** son 5 saniyeni 2 kat hızla geriye oynatır: geçtiğin yoldan geri gidersin; can, açlık, hava ve yanma da geri döner. Bu sırada hasar almazsın. Survival'da 30 sn bekleme süresi vardır.

Bu sürede kırdığın bloklar geri gelir, koyduğun bloklar kaldırılıp eşyası sana iade edilir.

- Geri gelen bloğun düşürdüğü eşya yerden veya envanterinden geri alınır. Onu attıysan, harcadıysan ya da sandığa koyduysan ve envanterinde aynısından başka yoksa blok kırık kalır.
- Kırdığın yere bu arada kum, çakıl gibi bir şey düştüyse o blok geri gelmez.
- Sandık, fırın gibi içi dolu bloklar geri alınmaz. Kova, çapa ve kemik tozu işlemleri de geri alınmaz.
- Moblar, mermiler ve attığın eşyalar etkilenmez.

Tarif: ortada Saat, iki yanında Ametist Parçası, üstünde ve altında Altın Külçesi.

---

## Paradoks Aynası (`Paradox Mirror`)

**Sağ Tık:** 5 saniye önceki seni çağırır. Pembe hayalet ikizin son 5 saniyede yürüdüğün yolu yeniden yürür; o sürede vurduğun canlılara aynı silahla, aynı hasarla, aynı anda yeniden vurur ve attığın okları yeniden atar. Sonra kaybolur. Vuruşları senin vuruşun sayılır (öldürdüğü canlının ödülü sana kalır); silahının büyüleri de onunla gelir. Attığı oklar yerden toplanamaz.

- Vurduğun canlı ikizin uzanabileceği yerden (6 blok) uzaklaştıysa o vuruş boşa gider.
- Cep Saati ile geri sardığın anları ikiz tekrar etmez: o anlar hiç yaşanmamış sayılır.
- Aynı anda tek ikizin olur. Survival'da 30 sn bekleme süresi vardır.
- İkiz hasar almaz, kayda geçmez ve zaman alanlarından etkilenmez. Sen ölürsen, boyut değiştirirsen ya da çıkarsan kaybolur.

| Sol | Orta | Sağ |
|---|---|---|
| | Glass | |
| Amethyst Shard | Pocket Watch | Amethyst Shard |
| | Glass | |

---

## Güvenlik

- Bir Zaman Çapasının ayarlarını (menü ve Faz Kumpası) yalnızca onu koyan oyuncu veya operatör değiştirebilir; doğuş koruması da geçerlidir. Kapatmak için `config/chronofield.json` içinde `anchorOwnerOnly: false`. Bu sürümden önce koyulan çapaların sahibi yoktur.
- Hayatta kalma modunda Faz Kumpası ile alan çapadan uzağa taşınamaz.
- Çapa ayar paketlerine hız sınırı vardır.
- İşçiler yalnızca sandıktan aldıkları eşyanın bloğunu koyabilir (oynanmış kayıt dosyasına karşı).

---

## Geri sarma ve döngü kuralları

- Senin yere attığın veya ölünce düşen eşyalar geri sarılmaz; yerinde kalır.
- Geri sarılan bir bloktan veya mobdan topladığın eşya envanterinden geri alınır. Harcadıysan (ör. işlediysen) geri alınamaz; blok yine de geri gelir.
- Loop oynarken, döngünün üzerine yazacağı noktaya blok koyulamaz (yoksa kaybolurdu). Üst katman kaydederken koyduğun bloklar harcanmaz.
- Geri sarılan alanda kırktığın koyunun yünü geri alınır ama koyun kırkılmış kalır.

---

## Ölüm Sigortası (`Death Insurance`)

Ana veya sol elde tutarken ölümcül darbe alırsan ölmek yerine **10 saniye** geriye oynatılırsın (Cep Saati gibi, blokların da geri alınır). Envanterde durması yetmez.

- 5 dakika bekleme süresi vardır. Zararlı efektler (zehir, wither vb.) temizlenir, geri sarmadan sonra 2 sn hasar almazsın.
- `/kill` komutuna karşı işlemez. Dünyaya yeni girdiysen veya boyut değiştirdiysen geçmiş kısa olur.

Tarif: üstte Yankı Parçası, ortada Cep Saati ve iki yanında Elmas, altta Altın Elma.

---

## Hayalet İşçiler

1. Zaman Çapasının **bitişiğine bir sandık** koy (depo).
2. Çapa menüsünde `Mode: LOOP` ve `Workers: ON` seç, sonra `Rec` tuşuna bas.
3. Kayıt süresince alanın içinde blok kır, koy veya yaratıklara yakın dövüşle vur. Kayıt bitince hayaletler bunları **gerçekten** tekrarlar.

**Savaş yankısı:** hayalet, kayıtta vurduğun yerin yakınındaki aynı türden yaratığa (canavar vurduysan herhangi bir canavara) aynı hasarı verir.
Silahla vurduysan aynı silah sandıkta olmalıdır (aşınır). Oyunculara, isim verilmiş yaratıklara ve evcil hayvanlara asla vurmaz. Ölen yaratığın düşürdükleri sandığa girer.

**Durum yazısı:** işçi bir şey yapamıyorsa adının yanında nedeni yazar (sandık yok, malzeme bitti, alet/silah yok, sandık dolu, ekin büyüyor).

- Koydukları bloklar sandıktan harcanır, kırdıklarından düşenler sandığa girer.
- Ekinleri yalnızca yeniden olgunlaştığında toplarlar.
- Kazma gerektiren bloklar için sandıkta uygun alet olmalıdır (aşınır).
- Sandık, fırın gibi içi dolu bloklar ile kapı ve yatak gibi iki parçalı bloklara dokunmazlar.
- Bir işçi iş yaptığında o alanın Rewind geçmişi temizlenir (eşya kopyalanmasını önlemek için).
- İşçi kayıtları dünyayla birlikte kaydedilir; dünyaya yeniden girince çalışmaya devam eder. (Workers kapalı, normal Loop kayıtları kaydedilmez.)

---

## Kinetik Depolama ve Toplu Mermi Yönlendirme

1. Bir **Stasis** alanı aç (Anchor, Chrono Orb veya Faz Kumpası ile) ve alana ok/mermi at (veya iskelet/ghast atışlarını yakala).
2. **Kinetik Şarj (Tekil Mermi):** Donmuş oka/mermiye elinle veya herhangi bir eşyayla **Sol Tıkla** vur.
   - Her vuruşta kinetik şarj artar (**en fazla `5/5`**), okun hızı ve hasarı yükselir, ok kritik hale gelir ve yönü vurduğun bakış yönüne çevrilir.
   - **Yalnızca mermilerde çalışır** (`Arrow`, `Fireball`, `Trident`, `Snowball` vb.); moblara vurduğunda fırlatmaz.
3. **Toplu Yönlendirme:** Faz Kumpası elindeyken havaya **Eğil + Sağ Tık** yap; 12 blok içindeki tüm donmuş mermiler baktığın hedefe kilitlenir.
4. Stasis'i kapattığında tüm mermiler depolanan hız ve yönleriyle aynı anda fırlar.

---

## Anchor Alan Kaydırma

Zaman alanı, çapanın üzerinde ortalanmak zorunda değildir: Anchor menüsünün **General** sekmesindeki **X / Y / Z** kaydırıcıları alanı tam blok adımlarla taşır, **`0`** düğmesi sıfırlar.

- Çapa her zaman kendi alanının içinde kalır: **Sphere** için kayma uzunluğu en fazla `yarıçap − 1`, **Box** için her eksende en fazla `yarı boyut − 1` bloktur. Yarıçapı küçültmek kaymayı da daraltır.
- Faz Kumpası ile çizdiğin özel kutular, yalnızca kayma değiştirildiğinde (şeklini koruyarak) ötelenir.

---

## Faz Bloğu (`Phase Block`)

Yalnızca seçtiğin zaman akışında katı olan, diğer anlarda her şeyin içinden geçtiği bir blok. Varsayılan olarak **durağan zamanda** (Stasis) katıdır.

| Ayar | Katı olduğu an |
|---|---|
| Durağan | zaman tamamen durmuşken |
| Yavaş | `0x` ile `1x` arasında |
| Normal | `1x`, Loop veya alan yokken |
| Hızlı | `1x` üzerinde |
| Geri sarım | Rewind alanında |

- **Sağ Tık** (elinde blok yokken): ayarı değiştirir. **Eğil + Sağ Tık** (iki el de boş): tersine çevirir (seçilen an *dışında* katı olur). İki işlem de aynı ayardaki, yüzeyden bitişik bütün bloklara uygulanır (en çok 512).
- Başka bir Faz Bloğuna yaslayarak koyduğun blok onun ayarını kopyalar.
- İçinde bir canlı (izleyiciler hariç) varken katılaşmaz, boşalmasını bekler.
- Açıkken ışık ve mermiler geçer; soluk çerçevesi görünür ve kırılabilir. Redstone iletmez.

Tarif (8 adet): köşelerde 4 Ametist Parçası, kenarlarda 4 Cam, ortada İnci (Ender Pearl).

---

## Dönüş İncisi (`Return Pearl`)

Fırlattığın yere ışınlar, **4 saniye** sonra seni attığın noktaya (bakış yönünle birlikte) geri çeker. Eşya harcanmaz: 64 dayanıklılığı vardır (her atış 1), İnci (Ender Pearl) ile onarılır.

- **Sağ Tık:** fırlatır. İnci uçarken ya da sen uzaktayken sağ tık yalnızca kalan süreyi gösterir.
- **Eğil + Sağ Tık:** uzaktaysan dönüşü iptal eder ve olduğun yerde kalırsın (bekleme **iki katı**); inci hâlâ uçuyorsa onu yok eder.
- Bekleme süresi (10 sn) tur bitince başlar. İnciyi bıraksan, sandığa koysan ya da kırılsa bile dönüş gerçekleşir.
- Stasis'te donmuşken ya da Cep Saati ile geri sarılırken geri sayım durur.
- Dönüş noktası kapanmışsa 3 blok yukarısı ve çevresi denenir; hiç yer yoksa olduğun yerde kalırsın.
- Ölüm, boyut değiştirme ya da izleyici moduna geçiş turu ışınlamadan bitirir. İnci portallardan geçmez.

Tarif: ortada İnci, üstünde Saat, dört köşede Ametist Parçası.

---

## Anchor Hedef Filtresi

Her Zaman Çapası varsayılan olarak **`All`** modundadır (tüm mobları ve blokları etkiler).

- **`All`:** Her şeyi etkiler (varsayılan, ek yük yok).
- **`Only` (Whitelist):** Yalnızca `Mobs(...)` listesine eklediğin varlık türlerini etkiler; diğer moblar ve bloklar normal `1.0x` hızda çalışır.
- **`Excl` (Blacklist):** Listeye eklediğin varlık türleri **hariç** her şeyi etkiler.
- **`Host` (Hostiles):** Yalnızca düşman mobları (`Enemy`), mermileri ve ateşlenmiş TNT'yi etkiler; pasif moblar, köylüler ve bloklar etkilenmez.

**Kullanımı:** Anchor menüsünde **`Mobs(N)`** butonuna tıkla → üstteki arama kutusundan istediğin mobu veya varlığı (vanilla veya diğer modlardan) ara → tek tıkla ekle/çıkar → **`Back to Anchor`** → **`Done`**. *(Etrafındaki moblar listenin en üstünde otomatik görünür; `All` modundayken ilk mobu eklediğinde otomatik `Only` moduna geçer.)*

---

## Senkronize Anchor Zinciri (Chrono-Link)

Birden fazla odayı veya bölgeyi tek bir ana Anchor'dan kontrol etmek için:
1. Faz Kumpası ile **Ana Anchor**'a **Eğil + Sağ Tık** yap (kaynak seçilir).
2. **Takipçi Anchor**'a **Eğil + Sağ Tık** yap (bağlantı kurulur; A → B → C şeklinde zincir uzatılabilir, döngü korumalıdır).
3. Artık Ana Anchor'da yaptığın **Aktif/Pasif**, **Mod (`Dilation`/`Stasis`)**, **Hız**, **Rewind** ve **Clear History** komutları zincirdeki tüm takipçi Anchor'larda aynı anda tetiklenir. Ana Anchor `Analog Redstone` modundaysa sinyal gücü de zincire aktarılır.

---

## Zaman Küresi (Chrono Orb) ve Hayatta Kalma Enerjisi

- **Zaman Küresi (`Chrono Orb`):**
  - **Sağ Tık:** Fırlatır; çarptığı yerde geçici bir cep alanı açar.
  - **Eğil + Sağ Tık:** Modu değiştirir — **STASIS** (`0.0x`, 6 sn), **SLOW-MO** (`0.15x`, 8 sn) veya **ACCELERATE** (`2.5x`, 8 sn).
  - Kendini atan oyuncu o cep alanından otomatik muaf tutulur. Süresi dolunca alan kendiliğinden kaybolur.
  - Fırlatıcıya (dispenser) konan küreler de fırlatılır; o zaman kimse muaf olmaz.
- **Zamansal Kapasitör (`Temporal Capacitor`):**
  - Creative modda yerleştirilen veya `/chronofield` komutuyla açılan alanlar sınırsız Flux kullanır.
  - Survival modda Anchor'ın bitişiğine (6 yönden herhangi birine) bir veya daha fazla **Zamansal Kapasitör** koyarak Flux sağlayabilirsin. Kapasitöre sağ tıklayarak anlık doluluğunu görebilir veya XP aktarabilirsin; Redstone sinyali pasif şarj hızını artırır.

---

## Zaman Aletleri

### Kum Saati (`Hourglass`)
**Sağ Tık:** 6 saniyeliğine etrafındaki 6 blokluk küreyi `0.25x` hıza düşürür. Küre seninle birlikte hareket eder, sen ise tam hızda kalırsın: oklar, moblar, düşen bloklar ağır çekimde geçer. Survival'da 45 sn bekleme süresi vardır. Ölürsen, oyundan çıkarsan ya da boyut değiştirirsen küre kapanır.

Tarif: üst ve alt sırada Altın Külçesi, ortada Kum – Ametist Parçası – Kum.

### Yaşlandırma Asası (`Aging Wand`)
- **Sağ Tık (blok):** blok, birkaç dakikalık beklemeyi bir anda yaşar: ekin büyür, bakır oksitlenir, fidan ağaç olabilir.
- **Eğil + Sağ Tık (blok):** zamanı geri alır. Çatlak ve yosunlu taş tuğlalar düzelir, hasarlı örs onarılır, bakırın pası bir kademe çözülür, bitkiler bir evre küçülür.
- **Sağ Tık (yavru hayvan):** büyütür. **Eğil + Sağ Tık (yetişkin):** yavru yapar.
- Her başarılı kullanım 1 dayanıklılık harcar (128). Sandık gibi içi dolu bloklara ve zaman alanlarından etkilenmeyen bloklara işlemez.

Tarif: çapraz olarak Çubuk, Kemik Tozu, Ametist Parçası.

### Kronoklu Ok (`Chrono Arrow`)
Yayla, arbaletle veya fırlatıcıyla atılır. Vurduğu canlıyı 3 saniye dondurur (oyuncular ve boss'lar hariç). Bir bloğa saplanırsa orada 3 saniyelik, 2.5 blokluk küçük bir Stasis balonu açar; oku atan oyuncu o balondan muaftır.

Tarif: ortada Ametist Parçası, dört yanında Ok → 4 Kronoklu Ok.

---

## Zaman Blokları

### Kronokayıtçı (`Chrono Recorder`)
Arkasından gelen redstone sinyalini kaydeder (en çok 60 sn) ve önüne döngü halinde çalar. Yerleştirirken baktığın yön çıkış yönüdür.
- **Sağ Tık:** boşta → kayıt → çalma → boşta. **Eğil + Sağ Tık (boşta):** eski kaydı yeniden çalar.
- Kayıt, sunucu yeniden başlasa da saklanır. Zaman alanındaki kayıtçı yerel zamana uyar: `2x` alanda iki kat hızlı çalar, Stasis'te durur.

Tarif: üstte Redstone – Saat – Redstone, ortada Taş – Kuvars – Taş, altta 3 Taş.

### Zamansal Sensör (`Temporal Sensor`)
Bulunduğu yerdeki zamanın akışını redstone sinyaline çevirir; zaman alanlarından kendisi etkilenmez, Stasis içinde de okumaya devam eder.

| Durum | Sinyal |
|---|---|
| alan yok | 0 |
| Dilation `0.25x` / `1x` / `2x` / `4x` | 2 / 3 / 6 / 11 |
| Loop | 13 |
| Rewind | 14 |
| Stasis | 15 |

**Sağ Tık:** anlık okumayı gösterir. Tarif: üstte 3 Cam, ortada Kuvars – Ametist Parçası – Kuvars, altta 3 Düz Taş Basamak.

### Kronometre Kapısı (`Chronometer Gate`)
İki kapı bir parkur kurar: ilkinden geçince koşun kaydedilmeye başlar, sonuncudan geçince süre durur ve koşun bir **hayalet** olarak geri oynatılır.
- Koyduğun ilk kapı başlangıç, sonraki (aynı boyutta, en fazla 256 blok ötede) bitiş olur. Faz Kumpası ile eğilip önce başlangıca, sonra bitişe sağ tıklayarak da bağlayabilirsin. Kapılardan biri kırılırsa bağ kopar ve kayıtlar silinir.
- Tetik, kapının üstündeki görünmez düzlemdir: 4 blok yüksekliğinde, 1–9 blok genişliğinde (varsayılan 3). İki yönden de geçiş sayılır; Elytra ve atla da atlanmaz, ışınlanma sayılmaz.
- **Sağ Tık:** açık/kapalı · kayıt geçince ya da redstone ile başlasın · tekrar bitirince ya da redstone ile başlasın · sürekli ya da bir kez · en iyi koşuyla yarış · genişlik · kayıtları sil · en iyi ve son süre. Ayarları yalnızca sahibi ve operatörler değiştirir.
- Redstone ile kayıt: başlangıca gelen sinyal 8 blok içindeki en yakın oyuncunun koşusunu başlatır. Redstone ile tekrar: bitişe (ya da redstone ile kayıt kapalıyken başlangıca) gelen her yeni sinyal hayaleti açıp kapatır.
- Süre gerçek sunucu tick'iyle ölçülür, zamanı yavaşlatmak saati kandırmaz. Bir parkurda aynı anda 8 koşu, koşu başına en fazla 10 dakika. Yalnızca **son** ve **en iyi** koşu saklanır. Bitiş kapısı her bitişte kısa bir karşılaştırıcı sinyali (15) verir.
- Hayalet yalnızca görüntüdür: çarpışmaz, basınç plakasına basmaz, vurulamaz.

Tarif: `I C I / I A I / I R I` (I Demir Külçesi, C Saat, A Ametist Parçası, R Kızıltaş Tozu) → 2 Kronometre Kapısı.

### Çağ Değiştirici (`Era Shifter`)
Çevresindeki alanın ikinci bir halini saklar ve bir sinyalle dünyayı onunla, alttan yukarı kat kat, yer değiştirir.
- **Sağ Tık:** yarıçap (1–16; Hayatta Kalma'da en fazla 8), yükseklik (1–32; Hayatta Kalma'da 16), dikey kaydırma (−16…16), sınır çizgisi, **Çağı kaydet** ve **Değiştir**. Alanı değiştirmek kayıtlı çağı siler (onay ister). Ayarları yalnızca sahibi ve operatörler değiştirir.
- Her değişimde (düğme ya da redstone'un yükselen kenarı) dünyadaki bloklar saklananlarla takas edilir: arada yaptıkların bir sonraki değişimde geri gelir. Değişim sürerken gelen sinyal yok sayılır; alanın parçaları yüklü değilse bekler.
- **Dokunulmayanlar:** blok varlığı olanlar (sandık, çapa...), kırılamazlar, pistonlar, geçitler, ekinler ve büyüyen bitkiler, sıvılar ve `chronofield:era_shifter_blacklist` etiketi. Loop alanının içindeki bloklar da atlanır.
- **Hayatta Kalma:** kayıt bedavadır, bloklar değil. Eksik malzeme, Değiştirici'ye bitişik sandıklardan alınır (bloklar alttan üste yerleştiği için, alttan önce yukarıdan sökülecek olan malzemeyi de geçici olarak ister); yetmezse hiçbir şey olmaz ve eksikler söylenir. Artan her şey sandıklara döner. Creative oyuncunun koyduğu Değiştirici malzeme istemez.
- Yerleşen bir bloğun içinde kalan canlılar üstüne çıkarılır.

Tarif: `O C O / A E A / O C O` (O Obsidyen, C Saat, A Ametist Bloğu, E Ender Gözü).

---

## Zaman Büyüleri ve Mermi Aletleri

### Zaman Kalkanı (`Chrono Guard`) — kalkan büyüsü
Kalkanı kaldırıp bir mermiyi engellediğinde mermi düşmez: önünde asılı kalır ve sen döndükçe baktığın yöne döner. Kalkanı indirip **yeniden kaldırınca** tuttuğun bütün mermiler baktığın noktaya fırlar; artık senin mermindir. Fırlatmazsan 30 saniye sonra oldukları yere düşerler. En fazla 32 mermi tutulur. Büyü masasında ve köylülerde çıkar.

### Gecikme (`Delay`) — yay ve arbalet büyüsü
Attığın oklar havada durup emrini bekler. Silah elindeyken **R** (`Bekleyen Okları Bırak / İşaretle`, tuş ayarlarından değiştirilebilir) tuşuna basınca hepsi birden fırlar; basmazsan 30 saniye sonra kendileri gider. En fazla 32 ok bekler; fazlası en eskisini yollar.

**Hedef işaretleme:** eğilip (**Shift**) **R**'ye basınca baktığın canlı (48 blok içinde, arkasında duvar yoksa) sıradaki işaretsiz oka hedef olur; aynı canlıyı birden çok oka verebilirsin. İşaretli canlıların üstünde yalnızca senin gördüğün bir parıltı belirir. Bıraktığında işaretli her ok kendi canlısına gider (zayıf atılmış ok da oraya varacak kadar hızlanır) ve 3 saniye boyunca onu kovalar; işaretsizler eskisi gibi kendi yollarına devam eder. İşaretli okun beklemesi biterse o da kendi canlısına gider. Canlı ölmüşse ok kendi yoluna gider.

### Paradoks (`Paradox`) — nadir silah büyüsü
Vuruşundan bir saniye sonra aynı vuruş aynı hasarla bir kez daha iner. Topuzla ezme yaptıysan yer ikinci kez sarsılır ve çevredekiler yine savrulur; Kanal Açma (Channeling) yabasıyla yıldırım çağırdıysan ikinci bir yıldırım düşer. Her yankı silahtan 1 dayanıklılık alır, bir canlıya aynı anda tek yankı gelir. Büyü masasında çıkmaz: hazine sandıklarında bulunur. Zaman Borcu ile aynı silahta olmaz.

### Zaman Borcu (`Time Debt`) — silah büyüsü
Stasis'te (ya da Faz Kumpası ile tek başına) donmuş bir canlıya vurduğun darbeler o an inmez, borç olarak birikir: her vuruşta canlının üstünde parıltı, ekranında `Zaman Borcu: 3/16 vuruş, 21.0 hasar bekliyor` yazar. Zaman o canlı için yeniden akınca bütün borç **tek darbe** olarak birden iner ve canlıyı vuruşların geldiği yönden geri savurur. Bir canlıda en fazla 16 vuruş birikir. Canlı geri sarılırsa vuruşlardan önceki ana döner; borç silinir. Donmamış canlıya vuruş normal iner. Kılıç, balta, mızrak ve topuza; büyü masasında ve köylülerde çıkar. Paradoks ile aynı silahta olmaz. Borçlar bellekte tutulur, sunucu kapanırsa unutulur.

### Mermi Saptırıcı (`Projectile Redirector`)
Sana ve canlılara karşı katı bir blok, mermilere karşı açıktır. İçine giren ok, ateş topu veya yaba bir an durur, sonra geldiği hızla bloğun **ön yüzünden** çıkar. Koyarken baktığın yöne bakar; zincirleyerek mermiye yol çizebilirsin.

| Sol | Orta | Sağ |
|---|---|---|
| Copper Ingot | Amethyst Shard | Copper Ingot |
| Amethyst Shard | Dispenser | Amethyst Shard |
| Copper Ingot | Amethyst Shard | Copper Ingot |

### Geri Sarma Oku (`Rewind Arrow`)
Vurduğu canlıyı veya oyuncuyu (boss'lar, izleyiciler ve Zamansal Koruma/Bağışıklık sahipleri hariç) **5 saniye boyunca kaydeder**, ardından **adım adım geriye oynatarak** vurulduğu konuma, bakışa, cana, yanma ve hava durumuna döndürür.

Tarif: ortada Saat, dört yanında Ok → 4 Geri Sarma Oku.

### Eşzaman Oku (`Sync Arrow`)
Vurduğu iki canlının (mob veya oyuncu) zamanını **8 saniyeliğine birbirine bağlar**: biri donar, yavaşlar ya da hızlanırsa, normal akan diğeri de aynısını yaşar.
- İlk isabet hedefi 10 saniye işaretler; **farklı** bir hedefe ikinci isabet bağlantıyı kurar. Atan kişi hedef olamaz. Fırlatıcıdan çıkan oklar boyut başına ortak bir işaret kullanır.
- Her ikisi de zaten anormal zamandaysa herkes kendi zamanında kalır. Geri sarma, döngü ve Yarık kaosu aktarılmaz.
- Bağlı birine yeni ok yalnızca normal hasar verir. Zamansal Koruma/Bağışıklık sahipleri, boss'lar ve izleyiciler bağlanamaz.
- Süre dolunca, biri ölünce, boyut değiştirince, oyundan çıkınca ya da koruma kazanınca bağ kopar.

Tarif (şekilsiz): 4 Ok, 1 Ametist Parçası, 1 Kızıltaş Tozu, 1 İp → 4 Eşzaman Oku.

---

## Survival: Kronofaj, Başarımlar ve Rehber

### Kronofaj (`Chronophage`)
Bükülen zamanın çektiği küçük bir canavar. Yalnızca **Survival'da çalışan, flux ile beslenen** Zaman Çapası alanlarına ve yakınında Survival/Adventure oyuncusu varken gelir; Creative oyunculara ve Creative alanlara hiç gelmez. Çapaya sürünür, yanındaki kapasitörlerin flux'ını saniyede 40 birim yer ve yoluna çıkan oyuncuyu ısırır. Zaman alanları onu tutamaz. Her geri sarma bir sonrakinin gelme ihtimalini artırır (30 saniyede bir yaklaşık %3'ten %63'e kadar); alan başına aynı anda en fazla 3 tane olur. Öldürünce Ametist Parçası, bazen de Saat düşer.

### Başarımlar ve Rehber Kitap
`ChronoField` başarım sekmesi ilk Ametist Parçası ile açılır: Zaman Bekçisi, Nefesler Tutuldu, Göndericiye İade, Bekle..., Déjà Vu, Yıldırım İki Kez Düşer, O Kadar Hızlı Değil, Sapma, Haşere Kontrolü, Borç Tahsildarı, Her Okun Bir Adı Var ve Geçmişinle Tanış. İlk başarım **Rehber Kitap** tarifini açar: bir Kitap ile bir Ametist Parçasını birleştir. Kitap oyunun diline göre Türkçe veya İngilizce okunur.

---

## Komut Referansı (`/chronofield`)

Komutlar yönetici (`gamemaster` / OP) yetkisi gerektirir:

```text
/chronofield create <id> sphere <merkez> <yarıçap> <dilation|stasis|loop> [hız]
/chronofield create <id> box <köşe1> <köşe2> <dilation|stasis|loop> [hız]
/chronofield remove <id>
/chronofield list
/chronofield info <id>

/chronofield mode <id> dilation <0.05..4.0>
/chronofield mode <id> stasis
/chronofield mode <id> rewind <süre (örn. 10s / 200t)> [-2.0..-0.5]

/chronofield exempt <id> mode <none|listed_only|all_players>
/chronofield exempt <id> add|remove <oyuncular>

/chronofield filter <id> mode <all|whitelist|blacklist|hostiles>
/chronofield filter <id> add|remove <varlık_türü (örn. minecraft:zombie)>
/chronofield filter <id> clear

/chronofield visibility <id> <full|outline|hidden>

/chronofield loop <id> record <süre>
/chronofield loop <id> play
/chronofield loop <id> stop

/chronofield link <takipçiId> <anaId>
/chronofield unlink <takipçiId>

/chronofield config overlap <priority_multiplicative|newest|min_speed|max_speed>
/chronofield config causality <soft|strict>
```

---

## Yapılandırma (`config/chronofield.json`)

İlk çalıştırmada otomatik oluşturulan yapılandırma dosyasından genel sınırları düzenleyebilirsin:

| Anahtar | Varsayılan | Açıklama |
|---|---|---|
| `overlapRule` | `priority_multiplicative` | Çakışan alanların birleştirme kuralı |
| `causalityMode` | `soft` | Anti-dupe katılık seviyesi (`soft` / `strict`) |
| `maxRingBufferTicks` | `600` (30 sn) | Varsayılan Rewind geçmiş süresi |
| `maxRingBufferBytes` | `4194304` (4 MiB) | Alan başına baz Rewind RAM limiti |
| `maxMsPerTickPerField` | `4.0` | Alan başına TPS bütçe koruması (ms) |
| `maxSurvivalRadius` / `maxCreativeRadius` | `16` / `64` | Maksimum alan yarıçapı |
| `requireFluxInSurvival` | `true` | Hayatta kalma modunda Flux zorunluluğu |
| `caliperEntityStasisTicks` | `100` (5 sn) | Faz Kumpası tekil varlık dondurma süresi |
| `hourglassCooldownTicks` / `hourglassDurationTicks` | `900` / `120` | Kum Saati bekleme süresi ve balon süresi |
| `hourglassRadius` / `hourglassTimeScale` | `6.0` / `0.25` | Kum Saati balonunun yarıçapı ve hızı |
| `returnPearlDelayTicks` / `returnPearlCooldownTicks` | `80` / `200` | Dönüş İncisi dönüş süresi ve bekleme süresi (iptalde iki katı) |
| `enableEraShifter` | `true` | Çağ Değiştirici değişimlerini açar/kapatır |
| `eraShifterMaxSurvivalRadius` / `eraShifterMaxCreativeRadius` | `8` / `16` | Çağ Değiştirici'nin en büyük yarıçapı |
| `chronoArrowStasisTicks` | `60` | Kronoklu Ok'un vurduğu canlıyı dondurma süresi |

---

## Kaynak Koddan Derleme ve Kurulum

Bu depo doğrudan derlenebilir kaynak kodu ve Gradle Wrapper'ı içerir; ayrıca Gradle kurmana gerek yoktur.

### Gereksinimler
- **Java 25 (JDK 25)** kurulu olmalıdır (`java -version` ile doğrulayabilirsin).

### 1. Depoyu İndir
```bash
git clone https://github.com/PavahGit/ChronoFieldMod.git
cd ChronoFieldMod
```

### 2. Modu Derle (`.jar` Çıkartma)
- **Windows (PowerShell / CMD):**
  ```powershell
  .\gradlew.bat build --no-daemon
  ```
- **Linux / macOS:**
  ```bash
  ./gradlew build --no-daemon
  ```

Derleme bittikten sonra mod dosyası şu konumda oluşur:
```text
build/libs/chronofield-1.2.1.jar
```
*(Not: `chronofield-1.2.1-sources.jar` kaynak kod arşivi olduğundan oyun için sadece `chronofield-1.2.1.jar` dosyasını kullan.)*

### 3. Testleri Çalıştırma (Opsiyonel)
- Birim testleri:
  ```powershell
  .\gradlew.bat test --no-daemon
  ```
- Uçtan uca canlı Minecraft 26.4 Client GameTest paketi (özellik, hata ve performans testleri):
  ```powershell
  .\gradlew.bat runClientGameTest --no-daemon
  ```
- Yalnızca adında belirli bir kelime geçen senaryolar (örneğin performans testi):
  ```powershell
  .\gradlew.bat runClientGameTest --no-daemon -PtestFilter=perf
  ```

### 4. Oyuna Kurulum (Prism Launcher / Resmi Launcher)
1. **Minecraft 26.4** + **Fabric Loader (`0.20.1+`)** profili oluştur.
2. **Fabric API (26.4)** ve derlediğin **`chronofield-1.2.1.jar`** dosyasını profilin `mods` klasörüne at.
3. Oyunu başlat.

---

## Sahipler

- **PavahGit**
- **Claude**
- **Gemini**

---

## Özgür Kullanım

Bu proje herhangi bir lisans kısıtlaması olmadan paylaşılmıştır. Kaynak kodunu dilediğin gibi indirebilir, değiştirebilir, derleyebilir, paylaşabilir ve kendi projelerinde özgürce kullanabilirsin.
