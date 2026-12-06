#!/usr/bin/env bash
# Instala e deixa pronto o "Rede por cabo" no Fire TV, sem nenhum toque depois disso.
#   DEVICE=ip:porta APK=/caminho/ethernet-release.apk ./scripts/ethernet-setup.sh
# O que faz (tudo reversível com --uninstall):
#   1. instala o app;
#   2. pré-autoriza a VPN local (appops ACTIVATE_VPN), sem o diálogo de consentimento;
#   3. tira o app da otimização de bateria (o serviço não é suspenso);
#   4. liga o serviço e confirma, uma única vez, o pedido de acesso USB marcando
#      "usar por padrão" — a partir daí o Android concede sozinho a cada boot/reconexão.
set -euo pipefail
source "$(dirname "$0")/env.sh"
: "${DEVICE:?Defina DEVICE=ip:porta do Fire TV autorizado no ADB}"
PKG=com.firetvoslight.ethernet

if [[ "${1:-}" == "--uninstall" ]]; then
  adbd shell cmd appops set "$PKG" ACTIVATE_VPN default || true
  adbd shell dumpsys deviceidle whitelist "-$PKG" >/dev/null || true
  adbd uninstall "$PKG"
  echo "Removido. O Fire TV volta a usar só o Wi‑Fi."
  exit 0
fi

: "${APK:?Defina APK=/caminho/do/apk assinado}"
adbd install -r -g "$APK" >/dev/null
echo "instalado: $(adbd shell dumpsys package "$PKG" | grep -m1 versionName | tr -d ' ')"

adbd shell cmd appops set "$PKG" ACTIVATE_VPN allow
adbd shell dumpsys deviceidle whitelist "+$PKG" >/dev/null
# O serviço não é exportado; a tela invisível de conexão o liga (mesmo caminho do Android ao conectar).
adbd shell am start -n "$PKG/.AttachActivity" >/dev/null

# Pedido de acesso USB: aparece só se ainda não houver padrão salvo para o adaptador.
for _ in $(seq 1 10); do
  sleep 1
  adbd shell uiautomator dump /sdcard/cabo-ui.xml >/dev/null 2>&1 || continue
  XML="$(adbd shell cat /sdcard/cabo-ui.xml 2>/dev/null || true)"
  grep -qi 'USB' <<<"$XML" || continue
  if POS="$(python3 "$(dirname "$0")/ui_tap.py" "$XML" always)"; then
    # Fire OS: "Permitir sempre" já salva a autorização.
    adbd shell input tap $POS
  else
    # Android puro: marcar "usar por padrão" e confirmar.
    python3 "$(dirname "$0")/ui_tap.py" "$XML" checkbox | while read -r x y; do adbd shell input tap "$x" "$y"; done
    python3 "$(dirname "$0")/ui_tap.py" "$XML" button1 | while read -r x y; do adbd shell input tap "$x" "$y"; done
  fi
  echo "acesso USB concedido e salvo como padrão"
  break
done
adbd shell rm -f /sdcard/cabo-ui.xml >/dev/null 2>&1 || true

sleep 3
adbd shell dumpsys activity services "$PKG" | grep -m3 -E 'ServiceRecord|isForeground' || true
adbd logcat -d -s CaboRede | tail -15
