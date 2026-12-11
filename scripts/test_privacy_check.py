"""Trava a classe "dado pessoal no repositório público": cada tipo tem de ser barrado e os valores
fictícios de documentação têm de passar. Rodar: python3 -m unittest scripts/test_privacy_check.py"""
import importlib.util, os, tempfile, unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
# Lista privada vazia e controlada: o teste não depende (nem revela) os valores reais do dono.
_tmp = tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False)
_tmp.write("re:\\bbeltrano\\b\naa:bb:cc:00:11:22\n"); _tmp.close()
os.environ["TVLIGHT_PRIVATE_DENYLIST"] = _tmp.name
spec = importlib.util.spec_from_file_location("pc", ROOT / "scripts/privacy-check.py")
pc = importlib.util.module_from_spec(spec); spec.loader.exec_module(pc)
J = "".join  # monta os exemplos em pedaços: este arquivo também passa pela trava


class Blocks(unittest.TestCase):
    def blocked(self, line):
        self.assertTrue(pc.line_problems(line), f"deveria barrar: {line!r}")

    def test_each_class(self):
        for line in [
            J(["fulano", "@", "gmail.com"]), J(["/Us", "ers/fulano/x"]), J(["10.", "0.0.7"]), J(["172.", "20.1.1"]),
            J(["192.", "168.0.9"]), J(["2804:14c", ":1:2::5"]), J(["3c:5a:", "b4:01:02:03"]), J(["G0", "70ABCD12345678"]),
            J(["-----BEGIN ", "PRIVATE KEY-----"]), J(["177.", "45.10.200"]),
            "oi Beltrano", "Fulano Beltrano <1+fulano@users.noreply.github.com>", J(["AA-BB-CC-", "00-11-22"]), "aabbcc001122",  # lista privada: palavra, MAC com hífen e sem separador
        ]:
            self.blocked(line)

    def test_author_email(self):
        self.assertFalse(pc.author_ok(J(["fulano", "@", "gmail.com"])))
        self.assertTrue(pc.author_ok("contributors@tv-light.invalid"))


class Photos(unittest.TestCase):
    def test_personal_photos_blocked(self):
        read = lambda p: b""
        for p in ["fotos/viagem.jpg", "app/src/main/res/drawable-nodpi/eu.JPEG", "docs/selfie.heic", "docs/praia.png", "x.webp"]:
            self.assertTrue(pc.check_paths([p], read), p)
        self.assertEqual(pc.check_paths(["app/src/main/res/drawable-nodpi/wp_01_montanhas.webp", "app/src/main/res/mipmap-xhdpi/ic.png"], read), [])


class BrokenDenylist(unittest.TestCase):
    def test_control_char_entry_fails_loudly(self):
        import subprocess, sys
        f = tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False)
        f.write("re:\x08nome\x08\n"); f.close()
        env = dict(os.environ, TVLIGHT_PRIVATE_DENYLIST=f.name)
        r = subprocess.run([sys.executable, "-I", str(ROOT / "scripts/privacy-check.py"), "--all"], env=env, capture_output=True, text=True, cwd=ROOT)
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("Lista privada inválida", r.stderr)


class Allows(unittest.TestCase):
    def test_documentation_values(self):
        for line in ["192.0.2.1 198.51.100.2 203.0.113.9", "2001:db8::1 fe80::1 ff02::1:ff00:1",
                     "02:00:00:00:00:01 33:33:00:00:00:01 01:00:5e:00:00:fb ff:ff:ff:ff:ff:ff",
                     "8.8.8.8 1.1.1.1 2001:4860:4860::8888 127.0.0.1", "Fire OS 7.7.1.7",
                     "45:00:00:73:00:00:40:00:40:11:00:00:c0:a8:00:01", "noreply@anthropic.com",
                     "beltranos", "255.255.255.255 255.255.255.0 224.0.0.251 239.255.255.250",
                     "this@EcmDevice.downBps = 1; return@forEach", "DEVICE=192.168.1.X:5555", "$HOME/Library ~/x"]:
            self.assertEqual(pc.line_problems(line), [], line)


if __name__ == "__main__":
    unittest.main()
