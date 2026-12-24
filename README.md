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

## Como funciona

`MediaProjection` → `PersonDetector` (YOLOX-Tiny em ONNX Runtime, 100% no aparelho)
→ `Tracker` (confirmação, suavização, previsão) → `OverlayView` (desenho na taxa da tela).

- **Acessibilidade** (opcional, recomendada): usada só para hospedar a janela das
  caixas. Não lê conteúdo nem faz toques. Sem ela, usa a permissão de overlay.
- **Telas alongadas** são analisadas em dois blocos para achar pessoas pequenas.
- **Desempenho:** economia (1 bloco, ~3 análises/s no máximo), balanceado
  (2 blocos) e alta responsividade (2 blocos + tela inteira).
- **Limitações:** pode confundir macacos, bonecos, estátuas e fotos com pessoas;
  pessoas muito pequenas ou quase todas encobertas podem passar.

Em APK instalado por fora da loja, o Android 13+ pode bloquear a acessibilidade.
Libere em Configurações → Apps → Vision Overlay → menu ⋮ → Permitir configurações restritas.

## Como compilar

### Via GitHub Actions (recomendado)

1. Crie um repositório no GitHub e envie todos os arquivos deste projeto.
2. Vá em **Actions** → o workflow "Android CI" roda automaticamente a cada
   push, ou dispare manualmente em **Run workflow**.
3. Ao final, baixe o artifact `VisionOverlay` gerado.

### Localmente (Android Studio)

1. Abra a pasta do projeto no Android Studio (Hedgehog ou mais recente).
2. Deixe o Android Studio sincronizar/gerar o wrapper do Gradle.
3. Baixe `yolox_tiny.onnx` do release 0.1.1rc0 do YOLOX no GitHub e coloque
   em `app/src/main/assets/`.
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

