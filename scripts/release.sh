#!/usr/bin/env bash
# Gera os APKs assinados e o update.json de um release do GitHub (lido pelo atualizador do TV Light).
#   source scripts/signing-env.sh && ./scripts/release.sh [--publish]
# Sem --publish só prepara tudo numa pasta fora do repositório e imprime o comando `gh release create`.
# O release "latest" precisa ter o update.json com os DOIS apps (mesmo que um não tenha mudado), pois o app lê
# https://github.com/<repo>/releases/latest/download/update.json; a tag é v<versão do TV Light>.
set -euo pipefail
source "$(dirname "$0")/env.sh"
: "${TVLIGHT_KEYSTORE:?Rode antes: source scripts/signing-env.sh}"
REPO_SLUG="eloynunes/fire-tv-os-light"
PIN="cdf3fbfca79de9b92c6d4242bd90e0f44d34508da5341405706ef1af0f50f1a7"   # SHA-256 público do certificado do projeto
PUBLISH=0; [[ "${1:-}" == "--publish" ]] && PUBLISH=1
cd "$ROOT"

ver()  { sed -n "s/.*versionName = \"\(.*\)\"/\1/p" "$1/build.gradle.kts"; }
code() { sed -n "s/.*versionCode = \([0-9]*\)/\1/p" "$1/build.gradle.kts"; }
LV="$(ver app)"; LC="$(code app)"; EV="$(ver ethernet)"; EC="$(code ethernet)"
[[ -n "$LV" && -n "$LC" && -n "$EV" && -n "$EC" ]] || { echo "Não li as versões dos build.gradle.kts." >&2; exit 1; }

./gradlew :app:testReleaseUnitTest :app:lintRelease :app:assembleRelease \
          :ethernet:testReleaseUnitTest :ethernet:lintRelease :ethernet:assembleRelease

DIST="${DIST:-${TMPDIR:-/tmp}/tvlight-release-$LV}"
rm -rf "$DIST"; mkdir -p "$DIST"
L_APK="$DIST/tv-light-$LV.apk"; E_APK="$DIST/rede-por-cabo-$EV.apk"
BUILT_L="$(ls app/build/outputs/apk/release/*.apk | head -1)"
./scripts/sign-rotated.sh "$BUILT_L" "$L_APK" >/dev/null     # TV Light: rotação debug -> chave do projeto
cp ethernet/build/outputs/apk/release/ethernet-release.apk "$E_APK"  # já assinado pelo Gradle com a chave do projeto

BT="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)"
for f in "$L_APK" "$E_APK"; do
  # --min-sdk-version 28: confere o assinante atual (v3), o que o atualizador do app confere.
  digests="$("$BT/apksigner" verify --min-sdk-version 28 --print-certs "$f" | sed -n 's/.*certificate SHA-256 digest: //p')"
  [[ "$digests" == "$PIN" ]] || { echo "Certificado de $(basename "$f") difere do fixado." >&2; exit 1; }
done
echo "Assinaturas conferidas (certificado = fixado)."

sha() { shasum -a 256 "$1" | cut -d' ' -f1; }
size() { wc -c < "$1" | tr -d ' '; }
BASE="https://github.com/$REPO_SLUG/releases/download/v$LV"
cat > "$DIST/update.json" <<JSON
{"schema":1,"packages":[
{"package":"com.firetvoslight.ethernet","versionCode":$EC,"versionName":"$EV","url":"$BASE/$(basename "$E_APK")","sha256":"$(sha "$E_APK")","size":$(size "$E_APK")},
{"package":"com.firetvoslight.launcher","versionCode":$LC,"versionName":"$LV","url":"$BASE/$(basename "$L_APK")","sha256":"$(sha "$L_APK")","size":$(size "$L_APK")}
]}
JSON
printf 'TV Light %s e Rede por cabo %s.\n\nAtualização automática: os apps baixam o update.json deste release.\n' "$LV" "$EV" > "$DIST/notes.md"

CMD=(gh release create "v$LV" "$L_APK" "$E_APK" "$DIST/update.json" --repo "$REPO_SLUG" --title "TV Light $LV" --notes-file "$DIST/notes.md")
echo "Arquivos em: $DIST"
if (( PUBLISH )); then
  /usr/bin/python3 -I scripts/privacy-check.py --all
  "${CMD[@]}"
else
  printf 'Para publicar:\n  '; printf '%q ' "${CMD[@]}"; echo
fi
