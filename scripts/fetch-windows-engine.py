#!/usr/bin/env python3
"""下载并校验 ShadowRelay Windows 端 Wintun 数据面（sing-box + wintun.dll）。

用法：python scripts/fetch-windows-engine.py [--mirror-prefix URL]

默认从 GitHub 官方 release 下载；如果网络慢，可以传 --mirror-prefix，
例如 --mirror-prefix https://ghproxy.net/ 。下载后严格校验 SHA-256。
"""
import argparse
import concurrent.futures
import hashlib
import io
import os
import shutil
import sys
import time
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "packaging" / "windows" / "engine"
SING_URL = "https://github.com/SagerNet/sing-box/releases/download/v1.14.11/sing-box-1.14.11-windows-amd64.zip"
WINTUN_URL = "https://www.wintun.net/builds/wintun-0.14.1.zip"
SING_SHA = "8cccfc8e6c8f1fe5c52095f62140b86c0b507a94b94010db4281b7dec7c27405"
WINTUN_SHA = "07c256185d6ee3652e09fa55c0b673e2624b565e02c4b9091c79ca7d2f24ef51"
UA = {"User-Agent": "Mozilla/5.0 (ShadowRelay engine fetch)"}


def fetch_bytes(url: str) -> bytes:
    req = urllib.request.Request(url, headers=UA)
    with urllib.request.urlopen(req, timeout=60) as r:
        return r.read()


def fetch_parallel(url: str, label: str) -> bytes:
    req = urllib.request.Request(url, headers=UA)
    with urllib.request.urlopen(req, timeout=45) as r:
        final = r.geturl()
        total = int(r.headers.get("Content-Length", "0"))
    if total <= 0:
        return fetch_bytes(url)
    chunk = 1024 * 1024
    ranges = [(i, min(i + chunk - 1, total - 1)) for i in range(0, total, chunk)]
    buf = bytearray(total)
    done = 0
    started = time.time()

    def one(rng):
        lo, hi = rng
        last = None
        for attempt in range(6):
            try:
                r = urllib.request.Request(final, headers={**UA, "Range": f"bytes={lo}-{hi}"})
                with urllib.request.urlopen(r, timeout=90) as resp:
                    data = resp.read()
                if len(data) != hi - lo + 1:
                    raise IOError(f"bad length {len(data)}")
                return lo, data
            except Exception as e:  # noqa: BLE001
                last = e
                time.sleep(1 + attempt * 2)
        raise RuntimeError(f"分段下载失败 {lo}: {last}")

    with concurrent.futures.ThreadPoolExecutor(max_workers=12) as ex:
        for lo, data in ex.map(one, ranges):
            buf[lo:lo + len(data)] = data
            done += len(data)
            speed = done / max(0.01, time.time() - started) / 1024
            print(f"{label}: {done}/{total} bytes ({speed:.0f} KB/s)", flush=True)
    return bytes(buf)


def get_zip(url: str, expected_sha: str, label: str, mirror_prefix: str) -> zipfile.ZipFile:
    data = None
    errors = []
    candidates = [url]
    if mirror_prefix:
        candidates.insert(0, mirror_prefix.rstrip("/") + "/" + url)
    for candidate in candidates:
        try:
            print("下载", candidate, flush=True)
            data = fetch_parallel(candidate, label)
            break
        except Exception as e:  # noqa: BLE001
            errors.append(f"{candidate}: {e}")
            data = None
    if data is None:
        raise SystemExit("下载失败：\n" + "\n".join(errors))
    sha = hashlib.sha256(data).hexdigest()
    if sha != expected_sha:
        raise SystemExit(f"{label} SHA-256 不匹配：{sha}，期望 {expected_sha}")
    print(f"{label} 校验通过：{sha}", flush=True)
    return zipfile.ZipFile(io.BytesIO(data))


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--mirror-prefix", default=os.environ.get("SHADOWRELAY_ENGINE_MIRROR", ""))
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)

    sb = get_zip(SING_URL, SING_SHA, "sing-box", args.mirror_prefix)
    with sb:
        for info in sb.infolist():
            name = Path(info.filename).name
            if name in ("sing-box.exe", "libcronet.dll"):
                with sb.open(info) as src, open(OUT / name, "wb") as dst:
                    shutil.copyfileobj(src, dst)
            elif name == "LICENSE":
                with sb.open(info) as src, open(OUT / "LICENSE-sing-box.txt", "wb") as dst:
                    shutil.copyfileobj(src, dst)

    wu = get_zip(WINTUN_URL, WINTUN_SHA, "wintun", "")
    with wu:
        for info in wu.infolist():
            name = Path(info.filename).name
            if info.filename == "wintun/bin/amd64/wintun.dll":
                with wu.open(info) as src, open(OUT / "wintun.dll", "wb") as dst:
                    shutil.copyfileobj(src, dst)
            elif name == "LICENSE.txt":
                with wu.open(info) as src, open(OUT / "LICENSE-wintun.txt", "wb") as dst:
                    shutil.copyfileobj(src, dst)
    print("完成：", OUT)
    for p in sorted(OUT.iterdir()):
        print(f"  {p.name} {p.stat().st_size} bytes")
    return 0


if __name__ == "__main__":
    sys.exit(main())
