"""Check Intel deployment targets in the extracted jpackage Contents directory."""
import plistlib
import struct
import sys
from pathlib import Path

TARGET = (12, 7, 6)
X86_64 = 0x01000007


def check(name, version):
    print(f"{name}: macOS {'.'.join(map(str, version))}")
    if version > TARGET:
        raise SystemExit(f"{name} requires a newer OS than Monterey 12.7.6")


def deployment_target(stream):
    # Thin little-endian mach_header_64 followed by variable-size load commands.
    cpu, _, _, count, _, _, _ = struct.unpack("<7I", stream.read(28))
    if cpu != X86_64:
        raise ValueError("Expected x86_64")
    for _ in range(count):
        cmd, size = struct.unpack("<II", stream.read(8))
        body = stream.read(size - 8)
        if cmd == 0x32:  # LC_BUILD_VERSION
            platform, version = struct.unpack_from("<II", body)
            if platform != 1:
                raise ValueError("Expected macOS")
        elif cmd == 0x24:  # LC_VERSION_MIN_MACOSX
            version, = struct.unpack_from("<I", body)
        else:
            continue
        return version >> 16, (version >> 8) & 255, version & 255
    raise ValueError("Missing Mach-O deployment target")


def audit(root):
    for plist in root.rglob("Info.plist"):
        info = plistlib.loads(plist.read_bytes())
        minimum = info.get("LSMinimumSystemVersionByArchitecture", {}).get(
            "x86_64", info.get("LSMinimumSystemVersion")
        )
        if minimum:
            check(plist.relative_to(root), tuple(map(int, minimum.split("."))))

    # Compose extracts the host Skiko library and keeps the other CPU in its JAR.
    required = {"Img-to-SVG", "libjvm.dylib", "libskiko-macos-x64.dylib"}
    for path in root.rglob("*"):
        if not path.is_file():
            continue
        with path.open("rb") as stream:
            if stream.read(4) != bytes.fromhex("cffaedfe"):
                if path.suffix in {".dylib", ".jnilib"} or path.name in required:
                    raise SystemExit(f"Unexpected native format in {path}")
                continue
            check(path.relative_to(root), deployment_target(stream))
            required.discard(path.name)
    if required:
        raise SystemExit(f"Missing Intel binaries: {sorted(required)}")


if __name__ == "__main__":
    audit(Path(sys.argv[1]))
