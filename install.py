#!/usr/bin/env python3
"""Build Rigsby Android and install it on a phone connected by USB.

    python3 install.py        builds the app (JDK 17+ and the Android SDK) and installs it with adb

Set ANDROID_SERIAL to pick the phone when several are connected. Standard library only.
"""

from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
from pathlib import Path
from typing import NoReturn

ROOT = Path(__file__).resolve().parent
APP_ID = "com.rigsby.android"
APK = ROOT / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
ASSUME_YES = False

# --- small helpers ---------------------------------------------------------------------------------


def say(text: str = "") -> None:
    print(text, flush=True)


def step(text: str) -> None:
    say(f"\n==> {text}")


def fail(text: str) -> NoReturn:
    say(f"\nError: {text}")
    raise SystemExit(1)


def ask(question: str, default: bool = True) -> bool:
    if ASSUME_YES:
        return default
    hint = "[Y/n]" if default else "[y/N]"
    while True:
        answer = input(f"{question} {hint} ").strip().lower()
        if not answer:
            return default
        if answer in ("y", "yes"):
            return True
        if answer in ("n", "no"):
            return False


def choose(question: str, options: list[tuple[str, str]]) -> str:
    say(question)
    for i, (_, label) in enumerate(options, 1):
        say(f"  {i}) {label}")
    while True:
        answer = input(f"Choose 1-{len(options)}: ").strip()
        if answer.isdigit() and 1 <= int(answer) <= len(options):
            return options[int(answer) - 1][0]
        for key, _ in options:
            if answer.lower() == key:
                return key


def run(cmd: list[str], *, cwd: Path | None = None, check: bool = True, env: dict | None = None,
        quiet: bool = False) -> int:
    say("   $ " + " ".join(cmd))
    sink = subprocess.DEVNULL if quiet else None
    code = subprocess.call(cmd, cwd=cwd, env=env, stdout=sink, stderr=sink)
    if check and code != 0:
        fail(f"`{' '.join(cmd)}` failed (exit {code}).")
    return code


def output(cmd: list[str], **kwargs) -> str:
    return subprocess.run(cmd, capture_output=True, text=True, **kwargs).stdout


# --- uv ---------------------------------------------------------------------------------------------


def find_uv() -> str:
    found = shutil.which("uv") or next((str(p) for p in (Path.home() / ".local/bin/uv", Path.home() / ".cargo/bin/uv")
                                        if p.exists()), None)
    if found:
        return found
    step("uv (the Python package manager Rigsby uses) is not installed")
    if not ask("Install uv now from astral.sh?"):
        fail("uv is required: https://docs.astral.sh/uv/getting-started/installation/")
    run(["sh", "-c", "curl -LsSf https://astral.sh/uv/install.sh | sh"])
    found = shutil.which("uv") or str(Path.home() / ".local/bin/uv")
    if not Path(found).exists():
        fail("uv was installed but cannot be found; open a new terminal and run this again.")
    return found


def install_tool(uv: str, package_dir: str, command: str) -> Path:
    """`uv tool install --editable` the package; returns the command's path."""
    run([uv, "tool", "install", "--force", "--editable", package_dir], cwd=ROOT)
    bin_dir = Path(output([uv, "tool", "dir", "--bin"]).strip() or Path.home() / ".local/bin")
    path = bin_dir / command
    if not path.exists():
        fail(f"{command} was not installed at {path}.")
    on_path = str(bin_dir) in os.environ.get("PATH", "").split(os.pathsep)
    if not on_path:
        step(f"Adding {bin_dir} to your PATH")
        run([uv, "tool", "update-shell"], check=False)
        say(f"   Open a new terminal (or run: export PATH=\"{bin_dir}:$PATH\") to use `{command}`.")
    return path


# --- android ------------------------------------------------------------------------------------


def find_adb() -> str:
    candidates = [shutil.which("adb")]
    for var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if os.environ.get(var):
            candidates.append(str(Path(os.environ[var]) / "platform-tools" / "adb"))
    candidates.append(str(Path.home() / "Library/Android/sdk/platform-tools/adb"))
    candidates.append(str(Path.home() / "Android/Sdk/platform-tools/adb"))
    for c in candidates:
        if c and Path(c).exists():
            return c
    fail("adb was not found. Install Android platform-tools (or Android Studio) and try again.")


def pick_device(adb: str) -> str:
    lines = output([adb, "devices", "-l"]).splitlines()[1:]
    devices = [line.split() for line in lines if line.strip()]
    ready = [d for d in devices if len(d) > 1 and d[1] == "device"]
    unauthorized = [d for d in devices if len(d) > 1 and d[1] == "unauthorized"]
    if os.environ.get("ANDROID_SERIAL"):
        return os.environ["ANDROID_SERIAL"]
    if not ready:
        if unauthorized:
            fail("The phone is connected but not authorised: unlock it and accept the 'Allow USB debugging?' prompt.")
        fail("No phone found. Connect it by USB with USB debugging on (Settings > Developer options), then retry.")
    if len(ready) == 1:
        return ready[0][0]
    options = []
    for d in ready:
        model = next((part.split(":", 1)[1] for part in d if part.startswith("model:")), "")
        options.append((d[0], f"{d[0]} {model}".strip()))
    return choose("More than one device is connected:", options)


def install_android() -> None:
    adb = find_adb()
    serial = pick_device(adb)
    model = output([adb, "-s", serial, "shell", "getprop", "ro.product.model"]).strip()
    say(f"   Phone: {model or serial} ({serial})")
    build = not APK.exists() or ask("Build the app from source first (needs a JDK 17+ and the Android SDK)?")
    if build:
        step("Building Rigsby Android")
        gradlew = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
        run([str(gradlew), ":app:assembleDebug"], cwd=ROOT)
    if not APK.exists():
        fail(f"No APK at {APK}.")
    step(f"Installing on {model or serial}")
    run([adb, "-s", serial, "install", "-r", str(APK)])
    run([adb, "-s", serial, "shell", "monkey", "-p", APP_ID, "-c", "android.intent.category.LAUNCHER", "1"],
        check=False, quiet=True)
    say("""
Done: Rigsby Android is installed and open on the phone.

On the phone (the server URL is built in: RIGSBY_SERVER_URL, default https://server.rigsby.rahulbaradol.in):
  1. Start Rigsby: enter your email, then the code that arrives (once; Rigsby starts after signing in)
  2. Turn on the Rigsby accessibility service (Open accessibility settings)""")


# --- main ---------------------------------------------------------------------------------------


def main() -> None:
    global ASSUME_YES
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("-y", "--yes", action="store_true", help="accept the default answer to every question")
    ASSUME_YES = parser.parse_args().yes
    if sys.version_info < (3, 8):
        fail("Python 3.8 or newer is needed to run the installer.")
    install_android()


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        say("\nCancelled.")
        raise SystemExit(130)
