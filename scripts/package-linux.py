#!/usr/bin/env python3
"""Build the Linux x86_64 distribution from already built jars and a Temurin JRE 25 tree.

Usage:
  python scripts/package-linux.py --jre /path/to/jdk-25-jre --out dist/ShadowRelay-Linux-x64.tar.gz
"""
import argparse
import gzip
import os
from pathlib import Path
import shutil
import tarfile
import tempfile


def add_bytes(tar: tarfile.TarFile, name: str, text: str, mode: int) -> None:
    data = text.encode("utf-8")
    info = tarfile.TarInfo(name)
    info.size = len(data)
    info.mode = mode
    info.uid = info.gid = 0
    info.uname = info.gname = "root"
    info.mtime = 0
    import io
    tar.addfile(info, io.BytesIO(data))


def main() -> None:
    root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser()
    parser.add_argument("--jre", required=True, help="Path to extracted Linux x64 JRE 25 directory")
    parser.add_argument("--out", default=str(root / "dist" / "ShadowRelay-Linux-x64.tar.gz"))
    args = parser.parse_args()
    jre = Path(args.jre).resolve()
    server_jar = root / "shadowrelay-server/target/shadowrelay-server.jar"
    client_jar = root / "shadowrelay-client/target/shadowrelay-client.jar"
    for required in (jre / "bin/java", server_jar, client_jar):
        if not required.exists():
            raise SystemExit(f"missing required input: {required}")
    out = Path(args.out).resolve()
    out.parent.mkdir(parents=True, exist_ok=True)
    package_root = "ShadowRelay-Linux-x64"
    with tempfile.TemporaryDirectory(prefix="shadowrelay-linux-") as temp:
        stage = Path(temp) / package_root
        stage.mkdir(parents=True)
        shutil.copytree(jre, stage / "runtime")
        (stage / "lib").mkdir()
        shutil.copy2(server_jar, stage / "lib" / "shadowrelay-server.jar")
        shutil.copy2(client_jar, stage / "lib" / "shadowrelay-client.jar")
        (stage / "data").mkdir()
        shutil.copy2(root / "packaging/linux/README-Linux.txt", stage / "README-Linux.txt")
        shutil.copy2(root / "packaging/linux/THIRD-PARTY-NOTICES.txt", stage / "THIRD-PARTY-NOTICES.txt")
        for name in ("shadowrelay-server", "shadowrelay-client"):
            shutil.copy2(root / "packaging/linux" / name, stage / name)
            os.chmod(stage / name, 0o755)
        (stage / "data" / ".keep").write_text("", encoding="utf-8")

        with open(out, "wb") as raw:
            with gzip.GzipFile(filename="", mode="wb", fileobj=raw, compresslevel=6, mtime=0) as gz:
                with tarfile.open(fileobj=gz, mode="w") as tar:
                    dir_info = tarfile.TarInfo(package_root)
                    dir_info.type = tarfile.DIRTYPE
                    dir_info.mode = 0o755
                    dir_info.uid = dir_info.gid = 0
                    dir_info.uname = dir_info.gname = "root"
                    tar.addfile(dir_info)
                    for path in sorted(stage.rglob("*")):
                        relative = path.relative_to(stage).as_posix()
                        arcname = f"{package_root}/{relative}"
                        if path.is_dir():
                            info = tarfile.TarInfo(arcname)
                            info.type = tarfile.DIRTYPE
                            info.mode = 0o755
                            info.uid = info.gid = 0
                            info.uname = info.gname = "root"
                            tar.addfile(info)
                            continue
                        if relative.startswith("runtime/bin/") or relative == "runtime/lib/jspawnhelper" or ".so" in path.name:
                            mode = 0o755
                        elif relative.startswith("runtime/") or relative.endswith(".jar"):
                            mode = 0o644
                        elif relative in ("shadowrelay-server", "shadowrelay-client"):
                            mode = 0o755
                        else:
                            mode = 0o644
                        info = tar.gettarinfo(str(path), arcname)
                        info.mode = mode
                        info.uid = info.gid = 0
                        info.uname = info.gname = "root"
                        info.mtime = 0
                        with open(path, "rb") as handle:
                            tar.addfile(info, handle)
    print(f"Wrote {out} ({out.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
