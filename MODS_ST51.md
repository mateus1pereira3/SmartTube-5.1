# SmartTube 5.1 (mod ST51) — o que foi alterado e como sobrevive a updates

Objetivo: sair **5.1 real (AC3/Dolby Digital)** do YouTube para passar por HDMI-ARC
até ao home theater (Mi Box Amlogic → TV Hisense → ARC → LG BH7520T).

Package: `org.smarttube.beta.st51` (instala ao lado da app normal).

## Como funciona
A box encaminha o AC3 para uma saída **OFFLOAD** (como a Netflix/Prime — confirmado
por REA em runtime: AC3 offload, 2 canais, 48000). O ExoPlayer 2.10.6 abria uma faixa
DIRECT normal, inválida nessa saída → `write -6` (DEAD_OBJECT). A solução abre a
`AudioTrack` em `setOffloadedPlayback(true)` e escreve o bitstream AC3 (5.1 dentro do
bitstream; transporte estéreo IEC61937). A fonte é reamostrada para 48000 (a saída AC3
por ARC só engata a 48 kHz).

## FICHEIROS NOVOS (nunca colidem com updates do upstream)
- `common/src/main/cpp/aften/**`            — encoder AC3 (aften 0.0.8)
- `common/src/main/cpp/ac3enc.c`            — wrapper JNI
- `common/src/main/cpp/CMakeLists.txt`      — build nativo (libac3enc.so)
- `common/.../versions/audio/Ac3Encoder.java`      — ponte Java<->nativo
- `common/.../versions/audio/Ac3EncoderSink.java`  — AudioSink offload (o nucleo)
- `common/.../versions/audio/St51Overlay.java`     — splash + selo Dolby
- `common/.../versions/audio/St51Initializer.java` — ContentProvider (auto-init no arranque)
- `common/src/main/res/drawable/st51_dolby.xml`    — simbolo Dolby Double-D

## 4 PONTOS DE INTEGRACAO no upstream (reaplicar se um update os reverter)
1. `common/build.gradle` — em defaultConfig: `ndkVersion`, `ndk { abiFilters ... }`;
   e `externalNativeBuild { cmake { path 'src/main/cpp/CMakeLists.txt' } }`.
2. `common/src/main/AndroidManifest.xml` — dentro de `<application>`:
   `<provider android:name="...audio.St51Initializer"
      android:authorities="${applicationId}.st51init" android:exported="false" />`
3. `common/.../versions/renderer/CustomOverridesRenderersFactory.java` —
   em `buildAudioRenderers`, quando `mPlayerTweaksData.isSurroundUpmixEnabled()`:
   `audioSink = new Ac3EncoderSink(context, new DefaultAudioSink(...));`
4. `smarttubetv/build.gradle` + `google-services.json` + `stbeta strings.xml` —
   sufixo `.st51` e nome "SmartTube 5.1".

## Porque NAO desaparece com updates
Tudo vive no ramo git **st51-5.1**. Os ficheiros novos nunca entram em conflito.
Para atualizar a partir do upstream: `git merge upstream/master` — só os 4 pontos acima
podem pedir merge manual, e este ficheiro diz exatamente o que reaplicar.

## Build
`gradle.bat :smarttubetv:assembleStbetaDebug`  (NDK 25.2.9519653 + cmake)

## Nota da box (uma vez)
`settings put global encoded_surround_output 2` ajuda a forçar o surround.
Reverter o audio da box: ver `reverter-audio.ps1`.

## Pausa sem ruido (keep-alive AC3)

Problema: com o video em pausa saiam "barulhos" (estatica) no home theater. Causa:
ao pausar, o `track.pause()` cortava o bitstream AC3/IEC61937 a meio e o recetor LG
(ARC, 2013) perdia o sync Dolby e soltava ruido.

Correcao (em `Ac3EncoderSink`): em vez de parar a faixa na pausa, descartamos o AC3
real ainda em buffer e mantemos o fluxo vivo com **silencio AC3 pre-codificado**
(thread `st51-keepalive`) -> o carrier Dolby nunca cai, o recetor fica em silencio
limpo. No resume paramos o silencio e re-ancoramos o relogio. Os frames de silencio
sao descontados da posicao (`silenceFrames`/`headBase`) para nao desalinhar o A/V.

## OTA (auto-update a partir do GitHub)

- Repo publico: https://github.com/mateus1pereira3/SmartTube-5.1 (branch `st51-5.1`).
- O SmartTube ja tem updater (`AppUpdatePresenter` + lib `appupdatechecker2`): le um
  manifesto JSON de `R.array.update_urls` e instala a APK indicada.
- `common/src/stbeta/res/values/update_urls.xml` aponta agora para o NOSSO manifesto:
  `https://raw.githubusercontent.com/mateus1pereira3/SmartTube-5.1/st51-5.1/ota/st51.json`
- Manifesto `ota/st51.json`: escolhe a entrada com maior `versionCode`; para
  armeabi-v7a usa `downloadUrlList`. Aponta para a APK na release `latest`.
- A APK vive na GitHub Release com tag `latest`, nome FIXO `SmartTube_5.1.apk`
  (URL constante entre versoes): .../releases/download/latest/SmartTube_5.1.apk

### Publicar uma nova versao (OTA)
1. Subir `versionCode` (e `versionName`) em `smarttubetv/build.gradle`.
2. Atualizar `ota/st51.json` (nova chave de versao + versionCode + changelog) e `git push`.
3. Build (ver abaixo). Renomear a APK para `SmartTube_5.1.apk`.
4. Substituir o asset `SmartTube_5.1.apk` na release `latest` do GitHub.
   A box deteta no arranque seguinte e pede para instalar.

### IMPORTANTE — chave de assinatura
A APK de update TEM de ser assinada com a MESMA chave da instalada, senao o Android
recusa ("signatures do not match"). Estes builds usam a `debug.keystore`
(`~/.android/debug.keystore`), estavel nesta maquina -> compilar SEMPRE aqui.
