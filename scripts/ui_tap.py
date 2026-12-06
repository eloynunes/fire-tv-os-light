#!/usr/bin/env python3
"""Acha um elemento num dump do uiautomator e imprime o centro dele ("x y").

Uso: ui_tap.py "<xml>" always|checkbox|button1
  always   -> "Permitir sempre" do diálogo de USB do Fire OS (android:id/button3)
  checkbox -> a caixa "usar por padrão" do diálogo de USB do Android puro
  button1  -> o botão OK (android:id/button1)
"""
import re
import sys
import xml.etree.ElementTree as ET


def center(bounds: str):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", bounds)
    if not m:
        return None
    x1, y1, x2, y2 = map(int, m.groups())
    return (x1 + x2) // 2, (y1 + y2) // 2


def main() -> int:
    xml, what = sys.argv[1], sys.argv[2]
    try:
        root = ET.fromstring(xml[xml.find("<?xml"):] if "<?xml" in xml else xml)
    except ET.ParseError:
        return 1
    for node in root.iter("node"):
        cls = node.get("class", "")
        rid = node.get("resource-id", "")
        if what == "checkbox" and cls.endswith("CheckBox") and node.get("checked") == "false":
            pass
        elif what == "button1" and rid == "android:id/button1":
            pass
        elif what == "always" and rid == "android:id/button3":
            pass
        else:
            continue
        c = center(node.get("bounds", ""))
        if c:
            print(*c)
            return 0
    return 1


if __name__ == "__main__":
    sys.exit(main())
