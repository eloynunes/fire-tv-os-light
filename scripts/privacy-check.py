#!/usr/bin/env python3
"""Trava de privacidade: o repositório é público, então nada que identifique o dono, a casa ou os
aparelhos dele pode entrar — nem em código, teste, doc, script, mensagem de commit ou autor.

Uso:
  privacy-check.py --staged          arquivos no índice (hook pre-commit)
  privacy-check.py --all             todos os arquivos versionados (CI e conferência geral)
  privacy-check.py --message ARQ     mensagem de commit (hook commit-msg)
  privacy-check.py --range REVS...   commits (args do git rev-list, ex.: A..B ou B --not --remotes) a publicar: autor, mensagem e linhas adicionadas (pre-push/CI)

Duas camadas:
  1. Padrões genéricos (valem para qualquer pessoa): e-mail, caminho de usuário, IPv4 de rede local,
     IPv6 global fora do bloco de documentação, MAC de fábrica, número de série Fire TV, chave privada.
     Valores de teste devem usar faixas de documentação: 192.0.2.0/24, 198.51.100.0/24, 203.0.113.0/24,
     2001:db8::/32 e MACs locais (segundo dígito 2, 6, A ou E) como 02:00:00:00:00:01.
  2. Lista privada (fora do repositório, só no computador do dono): um valor real por linha —
     e-mail, nome, MAC, serial, IP, prefixo IPv6, nome do Wi‑Fi. Os achados são mostrados sem o valor.
     Caminho: $TVLIGHT_PRIVATE_DENYLIST ou ~/Library/Application Support/TVLight/private-denylist.txt

Exceção pontual: uma linha com "privacy-check: allow" é ignorada (exige justificativa na revisão).
"""
import ipaddress
import os
import re
import subprocess
import sys

ALLOW_MARK = "privacy-check: allow"
FORBIDDEN_FILES = re.compile(r"(\.jks|\.keystore|\.p12|\.pfx|\.pem|\.key|adbkey(\.pub)?|lineage[^/]*\.bin|\.logcat|\.pcapng?|\.ab|bugreport[^/]*\.zip)$", re.I)
# Imagem só entra como recurso do app (fotos livres com crédito em docs/WALLPAPERS.md, ícones). Foto pessoal
# do descanso fica só no aparelho; fotos de celular (JPEG/HEIC) nunca entram, em pasta nenhuma.
PHOTO_FILES = re.compile(r"\.(jpe?g|heic|heif)$", re.I)
IMAGE_FILES = re.compile(r"\.(png|webp|gif|bmp)$", re.I)
IMAGE_DIRS = ("app/src/main/res/", "ethernet/src/main/res/")
SELF = "scripts/privacy-check.py"

EMAIL = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}")
EMAIL_OK = re.compile(r"@(?:[A-Za-z0-9-]+\.)*(?:invalid|example\.(?:com|org|net)|users\.noreply\.github\.com)$|^noreply@(?:anthropic\.com|github\.com)$", re.I)
USER_PATH = re.compile(r"(?:/Users/|/home/|C:\\Users\\)(?!Shared\b)([A-Za-z0-9._-]+)")
IPV4 = re.compile(r"(?<![\d.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?![\d.])")
IPV6 = re.compile(r"(?<![0-9A-Fa-f:])(?:[0-9A-Fa-f]{1,4}:){2,7}(?::|[0-9A-Fa-f]{1,4})?(?::[0-9A-Fa-f]{1,4})*(?![0-9A-Fa-f:])")
MAC = re.compile(r"(?<![0-9A-Fa-f:-])(?:[0-9A-Fa-f]{2}([:-]))(?:[0-9A-Fa-f]{2}\1){4}[0-9A-Fa-f]{2}(?![0-9A-Fa-f:-])")
FIRETV_SERIAL = re.compile(r"\bG0[0-9A-Z]{14}\b")
PRIVATE_KEY = re.compile(r"-----BEGIN (?:RSA |EC |OPENSSH |ENCRYPTED )?PRIVATE KEY-----")
# Endereços públicos conhecidos (DNS públicos) que podem aparecer em código sem identificar ninguém.
IPV6_OK = {ipaddress.ip_address(a) for a in ("2001:4860:4860::8888", "2001:4860:4860::8844", "2606:4700:4700::1111", "2606:4700:4700::1001")}
DOC6 = ipaddress.ip_network("2001:db8::/32")
# Redes de casa/operadora (RFC 1918 + CGNAT). Broadcast, multicast e máscaras não identificam ninguém.
LAN4 = [ipaddress.ip_network(n) for n in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10")]
# Rótulos do Kotlin (this@Classe.campo, return@forEach) parecem e-mail mas são código.
CODE_LABEL = re.compile(r"^(?:this|super|return|break|continue)@", re.I)


def denylist():
    path = os.environ.get("TVLIGHT_PRIVATE_DENYLIST") or os.path.expanduser("~/Library/Application Support/TVLight/private-denylist.txt")
    if not os.path.isfile(path):
        return []
    with open(path, encoding="utf-8") as f:
        items = [l.strip() for l in f if l.strip() and not l.lstrip().startswith("#")]
    # Entrada com caractere de controle (ex.: "\\b" virou backspace ao ser gravada pelo shell) nunca casaria:
    # parar em vez de conferir em silêncio com uma lista quebrada.
    broken = [n for n, v in enumerate(items, 1) if any(ord(ch) < 32 for ch in v)]
    if broken:
        sys.exit(f"Lista privada inválida (caractere de controle nas entradas {broken}): {path}")
    out = []
    for v in items:
        if v.startswith("re:"):  # expressão regular, ex.: re:\bfulano\b (palavra inteira)
            out.append(re.compile(v[3:], re.I))
            continue
        variants = {v.lower()}
        if MAC.fullmatch(v):  # MAC também sem separador e com hífen
            bare = re.sub(r"[:-]", "", v.lower())
            variants |= {bare, "-".join(bare[i:i + 2] for i in range(0, 12, 2))}
        out.append(variants)
    return out


DENY = denylist()


def line_problems(line):
    if ALLOW_MARK in line:
        return []
    found = []
    low = line.lower()
    for k, variants in enumerate(DENY, 1):
        if variants.search(line) if isinstance(variants, re.Pattern) else any(v in low for v in variants):
            found.append(f"valor da lista privada nº {k}")
    for m in EMAIL.finditer(line):
        if not EMAIL_OK.search(m.group(0)) and not CODE_LABEL.match(m.group(0)):
            found.append(f"e-mail: {m.group(0)}")
    for m in USER_PATH.finditer(line):
        if m.group(1) not in ("runner", "username", "you", "user", "name", "USER", "SEU_USUARIO", "<user>"):
            found.append(f"caminho de usuário: {m.group(0)}")
    for m in IPV4.finditer(line):
        try:
            ip = ipaddress.ip_address(m.group(0))
        except ValueError:
            continue
        if any(ip in n for n in LAN4):
            found.append(f"IPv4 de rede local: {m.group(0)} (use 192.0.2.x em exemplos)")
        elif ip.is_global and not ip.is_multicast and max(ip.packed) >= 10 and ip.packed[0] not in (1, 8, 9) and m.group(0) not in ("208.67.222.222", "208.67.220.220"):
            # IPv4 público que não é DNS conhecido: pode ser o IP de casa. Exemplos: 203.0.113.x.
            # Todos os octetos < 10 = número de versão (ex.: Fire OS 7.7.1.7), não endereço.
            found.append(f"IPv4 público: {m.group(0)} (use 203.0.113.x em exemplos)")
    for m in IPV6.finditer(line):
        try:
            ip = ipaddress.ip_address(m.group(0))
        except ValueError:
            continue
        if ip.version == 6 and ip.is_global and ip not in DOC6 and ip not in IPV6_OK:
            found.append(f"IPv6 global: {m.group(0)} (use 2001:db8::/32 em exemplos)")
    for m in MAC.finditer(line):
        first = int(m.group(0)[:2], 16)
        bare = re.sub(r"[:-]", "", m.group(0).lower())
        if first & 1 or first & 2 or bare in ("000000000000", "ffffffffffff") or bare.startswith("00005e0053"):
            continue  # multicast, local (sintético) ou documentação
        found.append(f"MAC de fábrica: {m.group(0)} (use 02:00:00:00:00:01 em exemplos)")
    if FIRETV_SERIAL.search(line):
        found.append("número de série de Fire TV")
    if PRIVATE_KEY.search(line):
        found.append("chave privada")
    return found


def check_text(name, text):
    bad = []
    for n, line in enumerate(text.splitlines(), 1):
        for p in line_problems(line):
            bad.append(f"{name}:{n}: {p}")
    return bad


def git(*args, check=True):
    return subprocess.run(["git", *args], capture_output=True, check=check).stdout


def decode(data):
    if b"\0" in data[:8192]:
        return None
    return data.decode("utf-8", errors="replace")


def check_paths(paths, reader):
    bad = []
    for p in paths:
        if p == SELF:
            continue
        if FORBIDDEN_FILES.search(p):
            bad.append(f"{p}: tipo de arquivo que não pode ir para o repositório")
            continue
        if PHOTO_FILES.search(p) or (IMAGE_FILES.search(p) and not p.startswith(IMAGE_DIRS)):
            bad.append(f"{p}: foto fora dos recursos do app (foto pessoal fica só no aparelho)")
            continue
        text = decode(reader(p))
        if text is not None:
            bad += check_text(p, text)
    return bad


def author_ok(email):
    return bool(EMAIL_OK.search(email)) and not line_problems(email)


def check_range(revs):
    bad = []
    for c in git("rev-list", *revs).decode().split():
        meta = git("show", "-s", "--format=%an%x00%ae%x00%cn%x00%ce%x00%B", c).decode("utf-8", "replace").split("\0", 4)
        for who, email in ((meta[0], meta[1]), (meta[2], meta[3])):
            if not author_ok(email):
                bad.append(f"commit {c[:9]}: e-mail de autor/committer pessoal ({email})")
            bad += [f"commit {c[:9]} (nome do autor): {p}" for p in line_problems(who)]
        bad += [f"commit {c[:9]} (mensagem){x.split(':', 1)[1]}" for x in check_text("msg", meta[4])]
        diff = git("show", "--format=", "--unified=0", "--no-color", "--no-ext-diff", c).decode("utf-8", "replace")
        current = "?"
        for line in diff.splitlines():
            if line.startswith("+++ "):
                current = line[6:] if line.startswith("+++ b/") else line[4:]
                if current != "/dev/null" and FORBIDDEN_FILES.search(current):
                    bad.append(f"commit {c[:9]} {current}: tipo de arquivo proibido")
            elif line.startswith("+") and current != SELF:
                bad += [f"commit {c[:9]} {current}: {p}" for p in line_problems(line[1:])]
    return bad


def main(argv):
    if not argv:
        print(__doc__)
        return 2
    mode = argv[0]
    if mode == "--staged":
        paths = git("diff", "--cached", "--name-only", "--diff-filter=ACMR", "-z").decode().split("\0")
        bad = check_paths([p for p in paths if p], lambda p: git("show", f":{p}"))
        bad += [f"autor do commit: {e}" for e in [git("config", "user.email", check=False).decode().strip()] if e and not author_ok(e)]
    elif mode == "--all":
        paths = git("ls-files", "-z").decode().split("\0")
        bad = check_paths([p for p in paths if p and os.path.isfile(p)], lambda p: open(p, "rb").read())
    elif mode == "--message":
        with open(argv[1], encoding="utf-8", errors="replace") as f:
            msg = "\n".join(l for l in f.read().splitlines() if not l.startswith("#"))
        bad = check_text("mensagem do commit", msg)
    elif mode == "--range":
        bad = check_range(argv[1:])
    else:
        print(__doc__)
        return 2
    if bad:
        print("Privacidade: bloqueado. O repositório é público; troque por valores fictícios de documentação:", file=sys.stderr)
        for b in bad:
            print("  " + b, file=sys.stderr)
        return 1
    if not DENY and mode != "--all" and not os.environ.get("CI"):
        print("Aviso: lista privada não encontrada; só os padrões genéricos foram conferidos.", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
