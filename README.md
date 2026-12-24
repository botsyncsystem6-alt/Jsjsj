# Vision Overlay

Aplicativo Android de visão computacional em tempo real: captura a própria
tela do aparelho (via `MediaProjection`), roda localmente um modelo de
detecção de **pessoas reais** e desenha um overlay transparente sobre as
posições detectadas, por cima de qualquer outro aplicativo em uso.

Não é um bot de jogo, não realiza cliques, não lê memória de processos e não
modifica nenhum outro aplicativo. Toda a inferência acontece no próprio
aparelho; o app **não usa permissão de internet** e não envia nenhum dado
para fora do dispositivo.

## Para que serve

Esta é uma base técnica genérica de "detecção + overlay em tempo real",
pensada para casos de uso legítimos, por exemplo:

- acessibilidade (realçar pessoas no campo de visão da câmera para quem tem
  baixa visão);
- enquadramento/assistência fotográfica;
- estudo e experimentação com visão computacional em Android.

**Uso proibido:** este projeto não deve ser usado para obter vantagem em
jogos online, vigilância não consentida de terceiros, ou qualquer finalidade
que viole os Termos de Serviço de terceiros ou a privacidade de outras
pessoas. Você é responsável pelo uso que fizer dele.

## O que está realmente implementado (sem simulações)

| Requisito | Status |
|---|---|
| Captura de tela via MediaProjection | ✅ Implementado (`DetectionService`) |
| Permissões oficiais do Android | ✅ `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `POST_NOTIFICATIONS` |
| Inferência local de IA (TensorFlow Lite) | ✅ `PersonDetector` — SSD MobileNet V1, COCO, 100% on-device |
| Filtro exclusivo de pessoas | ✅ Outras 79 classes do COCO são descartadas no código |
| Overlay transparente, não bloqueante | ✅ `OverlayView` + `WindowManager` (`FLAG_NOT_TOUCHABLE`) |
| Rastreamento temporal + suavização | ✅ `Tracker` (IoU matching + EMA) |
| Remoção imediata do overlay ao parar | ✅ `DetectionState.setRunning(false)` limpa o frame |
| Foreground Service + notificação obrigatória | ✅ `DetectionService` |
| UI PLAY/STOP + indicadores de permissão | ✅ `MainActivity` |
| Configuração básica de desempenho | ✅ Spinner com 3 níveis (economia/balanceado/alto) |
| GitHub Actions gerando APK | ✅ `.github/workflows/android.yml` |

### O que você precisa saber (limitações honestas)

- **Modelo de IA não está versionado no repositório.** O arquivo binário do
  modelo (`detect.tflite`, ~27 MB) não foi incluído no código-fonte entregue
  aqui. Em vez disso, o workflow do GitHub Actions baixa, em tempo de build,
  o modelo público oficial do TensorFlow (SSD MobileNet V1 quantizado,
  treinado no dataset COCO) diretamente dos servidores do Google, e o coloca
  em `app/src/main/assets/` antes de compilar. Isso é transparente no
  arquivo `.github/workflows/android.yml`. Se você compilar localmente sem
  rodar esse passo, o app detecta a ausência do modelo e informa isso na
  tela/log em vez de fingir que a detecção está funcionando.
- **Wrapper do Gradle (`gradlew`) não foi incluído.** O binário
  `gradle-wrapper.jar` não pôde ser gerado neste ambiente sem acesso à rede.
  Para contornar isso sem comprometer a reprodutibilidade do build, o
  workflow usa a action oficial `gradle/actions/setup-gradle@v4` com
  `gradle-version: '8.7'`, que provisiona o Gradle diretamente no runner do
  GitHub Actions — o build funciona de ponta a ponta sem precisar do
  wrapper. Se você quiser abrir o projeto no Android Studio localmente, gere
  o wrapper uma vez com `gradle wrapper --gradle-version 8.7` (precisa do
  Gradle instalado na sua máquina) ou deixe o próprio Android Studio gerá-lo
  ao importar o projeto.
- **Precisão do modelo:** o SSD MobileNet V1 é um modelo leve e rápido,
  adequado para rodar em tempo real em celulares, mas é menos preciso que
  modelos maiores (mAP ~21% no COCO 2017). Ele pode falhar em detectar
  pessoas parcialmente visíveis, muito pequenas na tela, ou em más condições
  de iluminação/contraste. Isso é uma limitação real do modelo, não um bug.
- **Distorção de proporção na entrada do modelo:** o modelo exige entrada
  quadrada (300×300). O frame capturado é redimensionado para esse formato
  antes da inferência. As coordenadas retornadas são normalizadas (0–1) e
  por isso mapeiam corretamente de volta para a proporção real da tela, mas
  a própria distorção na etapa de redimensionamento pode reduzir levemente a
  precisão da detecção em telas muito alongadas.
- **Substituição do modelo:** a arquitetura foi feita para permitir trocar o
  modelo facilmente. Para usar outro modelo de detecção de objetos
  compatível com o formato SSD (`locations`, `classes`, `scores`,
  `num_detections`), basta substituir `detect.tflite` e `labelmap.txt` em
  `app/src/main/assets/` e ajustar `PersonDetector.INPUT_SIZE` se o tamanho
  de entrada for diferente de 300×300.

## Arquitetura

```
app/src/main/java/com/visionoverlay/
├── MainActivity.kt                 UI: PLAY/STOP, permissões, nível de desempenho
└── detector/
    ├── DetectionService.kt         Foreground Service: MediaProjection, captura,
    │                               loop de inferência, ciclo de vida do overlay
    ├── PersonDetector.kt           Wrapper de inferência TensorFlow Lite
    ├── Tracker.kt                  Rastreamento temporal (IoU) + suavização (EMA)
    ├── OverlayView.kt              Canvas: desenho das caixas sobre a tela
    └── DetectionState.kt           Estado compartilhado em memória (StateFlow)
```

Fluxo de dados por frame:

```
MediaProjection → ImageReader → Bitmap → PersonDetector (TFLite)
   → Tracker (suavização) → DetectionState → OverlayView.render()
```

Tudo roda em `HandlerThread`/`CoroutineScope` próprios, fora da thread
principal, para não travar a interface.

## Permissões solicitadas e por quê

| Permissão | Motivo |
|---|---|
| `SYSTEM_ALERT_WINDOW` | Desenhar o overlay transparente sobre outros apps |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_MEDIA_PROJECTION` | Manter a captura ativa de forma visível e autorizada (Android 10+/14+) |
| `POST_NOTIFICATIONS` | Exibir a notificação obrigatória do serviço em primeiro plano (Android 13+) |
| Captura de tela (`MediaProjectionManager`) | Solicitada via diálogo oficial do sistema, por sessão, nunca persistida |

Nenhuma permissão de acessibilidade é usada — não há necessidade legítima
para o escopo deste app (apenas leitura de pixels + overlay), e permissões
de acessibilidade não devem ser usadas sem motivo claro e documentado.

## Como compilar

### Via GitHub Actions (recomendado)

1. Crie um repositório no GitHub e envie todos os arquivos deste projeto.
2. Vá em **Actions** → o workflow "Android CI" roda automaticamente a cada
   push, ou dispare manualmente em **Run workflow**.
3. Ao final, baixe o artifact `vision-overlay-debug-apk` gerado.

### Localmente (Android Studio)

1. Abra a pasta do projeto no Android Studio (Hedgehog ou mais recente).
2. Deixe o Android Studio sincronizar/gerar o wrapper do Gradle.
3. Baixe manualmente o modelo e coloque-o em `app/src/main/assets/`:
   - `detect.tflite` e `labelmap.txt` de:
     `https://storage.googleapis.com/download.tensorflow.org/models/tflite/coco_ssd_mobilenet_v1_1.0_quant_2018_06_29.zip`
4. Rode o app em um dispositivo físico (API 29+). Emuladores sem suporte a
   GPU/câmera adequado podem ter desempenho ruim na captura.

## Uso no aparelho

1. Abra o app e conceda a permissão de overlay (botão dedicado).
2. Toque em **PLAY**. O sistema pedirá autorização de captura de tela —
   aceite.
3. O overlay passa a desenhar caixas sobre pessoas detectadas, inclusive por
   cima de outros apps.
4. Toque em **STOP** (ou feche a notificação do serviço) para encerrar: a
   captura para, o overlay some imediatamente e o `MediaProjection` é
   liberado.

## Nível de desempenho

O spinner na tela inicial ajusta, em `DetectionService`:

- resolução de captura (divisor aplicado à resolução real da tela);
- intervalo mínimo entre frames processados (taxa de inferência).

Valores atuais: economia de bateria (~2 fps, captura em 1/3 da resolução),
balanceado (~5 fps, metade da resolução), alta responsividade (~10 fps,
~2/3 da resolução). Ajuste as constantes em `DetectionService` conforme o
hardware alvo.
