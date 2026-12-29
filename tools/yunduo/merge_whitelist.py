#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Merge the StarRange priv-app permission block into a head-unit whitelist.

    adb pull /system/etc/permissions/privapp-permissions-platform.xml \
        tools/yunduo/privapp-permissions-platform.xml
    python tools/yunduo/merge_whitelist.py
    python tools/yunduo/install_privapp.py --whitelist --host <HOST>
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(ROOT, "privapp-permissions-platform.xml")
FRAG = os.path.join(ROOT, "privapp-permissions-starrange.xml")

BLOCK = """    <privapp-permissions package="com.sgmwstarlight.starrange">
        <permission name="android.car.permission.CAR_VENDOR_EXTENSION"/>
        <permission name="android.car.permission.CAR_MILEAGE"/>
        <permission name="android.car.permission.CAR_DYNAMICS_STATE"/>
    </privapp-permissions>"""


def main():
    if not os.path.exists(SRC):
        sys.exit("missing full whitelist: " + SRC)
    text = open(SRC, encoding="utf-8").read()
    pattern = r'\s*<privapp-permissions package="com\.sgmwstarlight\.starrange">.*?</privapp-permissions>'
    if re.search(pattern, text, re.S):
        text = re.sub(pattern, "\n" + BLOCK, text, count=1, flags=re.S)
        action = "replaced existing StarRange block"
    else:
        idx = text.rfind("</permissions>")
        if idx < 0:
            sys.exit("no </permissions> closing tag in " + SRC)
        text = text[:idx] + BLOCK + "\n\n" + text[idx:]
        action = "inserted StarRange block"
    open(SRC, "w", encoding="utf-8", newline="\n").write(text)
    print(action, "->", SRC)


if __name__ == "__main__":
    main()
