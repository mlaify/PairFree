"""The release key of PearPair's Mac updates. PearPair is a fork of PairFree whose own releases are the Mac app only; the Mac app
checks a downloaded update against this key before it replaces itself. It is a key of its own: PairFree's release key
(tools/release_signing.py keygen, desktop/shell/.../UpdateKeyData.kt) stays upstream's and is not touched here.

    python3 tools/mac_update_key.py keygen --private ~/Keys/pearpair-mac-update.pem
        makes the key (ECDSA P-256, by openssl) and writes its public half into
        desktop/macos/src/macosArm64Main/kotlin/MacUpdateKeyData.kt. Commit that file. Keep the private file outside the
        repository, with a copy: without it no later release can be installed by the apps that carry this public half.

A release is then signed with PairFree's own tool, which signs any file:

    python3 tools/release_signing.py sign PearPair-0.30.0.1-macos-arm64.zip --private ~/Keys/pearpair-mac-update.pem
        writes PearPair-0.30.0.1-macos-arm64.zip.sig (64 bytes); upload both to the release tagged v0.30.0.1.
"""
import argparse
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import release_signing  # noqa: E402

KEY_FILE = release_signing.ROOT / "desktop" / "macos" / "src" / "macosArm64Main" / "kotlin" / "MacUpdateKeyData.kt"


def key_source(x: str, y: str) -> str:
    return (
        "// Written by tools/mac_update_key.py keygen. The public half of the key PearPair's Mac releases are signed with, as two 32-byte\n"
        "// coordinates in hex; empty until a key was made. It is not PairFree's release key (shell/UpdateKeyData.kt), which stays upstream's.\n"
        "package io.github.omegadestroyer.pairfree.macos\n\n"
        f'internal const val MAC_UPDATE_KEY_X = "{x}"\n'
        f'internal const val MAC_UPDATE_KEY_Y = "{y}"\n'
    )


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    k = sub.add_parser("keygen", help="make the Mac release key and write its public half into the Mac app's source")
    k.add_argument("--private", required=True, type=pathlib.Path)
    a = ap.parse_args()
    private = a.private.expanduser()
    if private.exists():
        sys.exit(f"{private} exists: not overwritten")
    if release_signing.ROOT in private.resolve().parents:
        sys.exit(f"{private} is inside the repository: keep the private key outside it")
    private.parent.mkdir(parents=True, exist_ok=True)
    release_signing.openssl("ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", str(private))
    private.chmod(0o600)
    x, y = release_signing.public_coordinates(private)
    KEY_FILE.write_text(key_source(x, y), encoding="utf-8", newline="\n")
    print("wrote", private, "(keep it outside the repository, and keep a copy)")
    print("public half written to", KEY_FILE.relative_to(release_signing.ROOT), ": commit it; every Mac release from now on needs a signature made with this key")


if __name__ == "__main__":
    main()
