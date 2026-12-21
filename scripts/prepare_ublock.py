#!/usr/bin/env python3
"""Готовит распакованный uBlock Origin к загрузке как встроенное расширение GeckoView.

GeckoView отказывается загружать встроенное расширение («Extension is invalid»), если в манифесте есть
ключи и разрешения, которых нет на Android. У uBO это sidebar_action, commands и разрешение menus.
Сам uBO без них работает: эти API он использует только на десктопе и проверяет их наличие.

Использование: prepare_ublock.py <папка с распакованным uBO>
"""
import json
import shutil
import sys
from pathlib import Path

ANDROID_UNSUPPORTED_KEYS = ("sidebar_action", "commands", "sidebar", "devtools_page", "chrome_settings_overrides")
ANDROID_UNSUPPORTED_PERMISSIONS = ("menus", "contextMenus", "menus.overrideContext")


def main() -> int:
    root = Path(sys.argv[1])
    manifest_path = root / "manifest.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    removed = []

    for key in ANDROID_UNSUPPORTED_KEYS:
        if key in manifest:
            del manifest[key]
            removed.append(key)

    for field in ("permissions", "optional_permissions"):
        perms = manifest.get(field)
        if isinstance(perms, list):
            for perm in ANDROID_UNSUPPORTED_PERMISSIONS:
                if perm in perms:
                    perms.remove(perm)
                    removed.append(f"{field}:{perm}")

    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")

    # Подпись AMO после правки манифеста всё равно недействительна, а встроенным расширениям она не нужна
    meta_inf = root / "META-INF"
    if meta_inf.is_dir():
        shutil.rmtree(meta_inf)
        removed.append("META-INF/")

    print("uBO manifest version:", manifest.get("version"))
    print("removed for Android:", ", ".join(removed) or "nothing")
    return 0


if __name__ == "__main__":
    sys.exit(main())
