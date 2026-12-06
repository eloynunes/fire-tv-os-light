#!/usr/bin/env bash
# Carrega a chave de assinatura do projeto para o Gradle. Uso: source scripts/signing-env.sh
# A chave fica fora do repositório e a senha no Chaveiro do macOS; nada disso vai para o git.
KEYSTORE="${TVLIGHT_KEYSTORE:-$HOME/Library/Application Support/TVLight/signing/tvlight-release.jks}"
if [[ ! -f "$KEYSTORE" ]]; then
  echo "Chave não encontrada em $KEYSTORE (o build release ficará sem assinatura)." >&2
  return 1 2>/dev/null || exit 1
fi
PW="$(security find-generic-password -a tvlight-release -s 'TV Light signing key' -w 2>/dev/null)" || {
  echo "Senha da chave não encontrada no Chaveiro." >&2; return 1 2>/dev/null || exit 1; }
export TVLIGHT_KEYSTORE="$KEYSTORE" TVLIGHT_KEY_ALIAS=tvlight
export TVLIGHT_STORE_PASSWORD="$PW" TVLIGHT_KEY_PASSWORD="$PW"
unset PW
