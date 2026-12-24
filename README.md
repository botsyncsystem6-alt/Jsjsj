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

Duas linhas de execução independentes:

- **Movimento** (todo frame): compara blocos entre frames e move as caixas junto
  com a pessoa e com a tela.
- **IA** (quando está livre): YOLOX em ONNX Runtime, 100% no aparelho. Passadas
  rápidas (entrada menor) são intercaladas com passadas completas, que acham as
  pessoas pequenas. O resultado é comparado com onde as caixas estavam no frame
  analisado e só então trazido para o presente.
- **Overlay:** uma cor e um número por pessoa, com uma linha do pé da tela até a
  caixa.

A notificação mostra quantos ms a IA leva no seu aparelho.

- **Acessibilidade** (opcional, recomendada): usada só para hospedar a janela das
  caixas. Não lê conteúdo nem faz toques. Sem ela, usa a permissão de overlay.
- **Desempenho (entrada rápida/completa):** mais rápido (Nano 352/512),
  equilibrado (Nano 416/640) e mais preciso (Tiny 512/640).
- **Limitações:** pode confundir macacos, bonecos, estátuas, objetos verticais e
  fotos com pessoas; pessoas muito pequenas ou encobertas podem passar.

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
3. Baixe `yolox_nano.onnx` e `yolox_tiny.onnx` do release 0.1.1rc0 do YOLOX,
   passe cada um por `tools/dynamic_model.py` e salve em `app/src/main/assets/`.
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

