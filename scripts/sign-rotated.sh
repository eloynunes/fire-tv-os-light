#!/usr/bin/env bash
# Assina um APK com rotação de chave (APK Signature Scheme v3): a chave antiga (debug, usada
# nas primeiras instalações) passa a confiança para a chave do projeto. Assim o Android 9+
# aceita atualizar uma instalação antiga sem desinstalar (mantém ajustes e permissões).
#   source scripts/signing-env.sh && ./scripts/sign-rotated.sh entrada.apk saida.apk
# Nada aqui imprime senha; as senhas vão para o apksigner por variável de ambiente.
set -euo pipefail
source "$(dirname "$0")/env.sh"
IN="${1:?APK de entrada}"; OUT="${2:?APK de saída}"
SIGNDIR="$HOME/Library/Application Support/TVLight/signing"
LINEAGE="${TVLIGHT_LINEAGE:-$SIGNDIR/lineage-debug-to-release.bin}"
OLD_KS="${TVLIGHT_OLD_KEYSTORE:-$HOME/.android/debug.keystore}"
: "${TVLIGHT_KEYSTORE:?Rode antes: source scripts/signing-env.sh}"
: "${TVLIGHT_STORE_PASSWORD:?}" "${TVLIGHT_KEY_PASSWORD:?}" "${TVLIGHT_KEY_ALIAS:?}"
export TVLIGHT_OLD_PASS="${TVLIGHT_OLD_PASS:-android}"   # senha pública padrão da chave debug do Android

BT="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)"
cp "$IN" "$OUT"
# --rotation-min-sdk-version 28: Fire OS 7 é Android 9; sem isso o apksigner recente só aplica a rotação no 13+.
"$BT/apksigner" sign \
  --ks "$OLD_KS" --ks-key-alias androiddebugkey --ks-pass env:TVLIGHT_OLD_PASS \
  --next-signer \
  --ks "$TVLIGHT_KEYSTORE" --ks-key-alias "$TVLIGHT_KEY_ALIAS" \
  --ks-pass env:TVLIGHT_STORE_PASSWORD --key-pass env:TVLIGHT_KEY_PASSWORD \
  --lineage "$LINEAGE" --rotation-min-sdk-version 28 \
  "$OUT"
"$BT/apksigner" verify --min-sdk-version 22 --print-certs "$OUT" | grep -E 'Signer|SHA-256' | sed -n 1,6p
