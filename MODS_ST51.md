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
