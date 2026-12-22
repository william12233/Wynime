#!/usr/bin/env python3
"""Sign the source-plugin index (ECDSA P-256 + SHA-256, DER signature).

The private key must stay offline and outside this repository; this script
refuses to write a private key inside the repo tree. The signature file is
`index.json.sig.json` next to `index.json`:

    {"algorithm": "ecdsa-p256-sha256", "keyId": "...", "signature": "<base64 DER>"}

The signature covers the raw bytes of index.json. See source/plugins/SIGNING.md.

Usage:
    # one-time: generate a keypair (private key outside the repo)
    python3 scripts/sign-plugin-index.py genkey --key-id official-2026 \
        --private-key ~/.wynime/plugin-index-key.pem

    # sign after every index.json change
    python3 scripts/sign-plugin-index.py sign \
        --index source/plugins/index.json \
        --private-key ~/.wynime/plugin-index-key.pem --key-id official-2026

    # verify
    python3 scripts/sign-plugin-index.py verify \
        --index source/plugins/index.json --public-key <base64-spki>
"""

import argparse
import base64
import hashlib
import json
import pathlib
import subprocess
import sys
import tempfile

ALGORITHM = "ecdsa-p256-sha256"
REPO_ROOT = pathlib.Path(__file__).resolve().parent.parent


def require_outside_repo(path: pathlib.Path) -> None:
    resolved = path.expanduser().resolve()
    if resolved == REPO_ROOT or REPO_ROOT in resolved.parents:
        sys.exit(f"refusing to place a private key inside the repository: {resolved}")


def openssl(args, **kwargs):
    return subprocess.run(["openssl", *args], check=True, capture_output=True, **kwargs)


def genkey(args) -> None:
    private_key = pathlib.Path(args.private_key).expanduser()
    require_outside_repo(private_key)
    private_key.parent.mkdir(parents=True, exist_ok=True)
    openssl(["genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256",
             "-out", str(private_key)])
    private_key.chmod(0o600)
    spki_der = openssl(["pkey", "-in", str(private_key), "-pubout", "-outform", "DER"]).stdout
    spki_b64 = base64.b64encode(spki_der).decode()
    fingerprint = hashlib.sha256(spki_der).hexdigest()[:16]
    print(f"private key: {private_key} (keep offline, never commit)")
    print(f"keyId: {args.key_id}")
    print(f"fingerprint: {fingerprint}")
    print("add to SourcePluginIndexTrust.officialTrustedKeys:")
    print(f'    TrustedIndexKey(keyId = "{args.key_id}", publicKeySpkiBase64 = "{spki_b64}"),')


def sign(args) -> None:
    index = pathlib.Path(args.index)
    private_key = pathlib.Path(args.private_key).expanduser()
    require_outside_repo(private_key)
    with tempfile.NamedTemporaryFile(delete=False) as tmp:
        sig_path = tmp.name
    try:
        openssl(["dgst", "-sha256", "-sign", str(private_key),
                 "-out", sig_path, str(index)])
        signature = pathlib.Path(sig_path).read_bytes()
    finally:
        pathlib.Path(sig_path).unlink(missing_ok=True)
    out = index.with_name("index.json.sig.json")
    out.write_text(json.dumps({
        "algorithm": ALGORITHM,
        "keyId": args.key_id,
        "signature": base64.b64encode(signature).decode(),
    }, indent=2) + "\n")
    print(f"wrote {out}")


def verify(args) -> None:
    index = pathlib.Path(args.index)
    sig_doc = json.loads(index.with_name("index.json.sig.json").read_text())
    if sig_doc.get("algorithm") != ALGORITHM:
        sys.exit(f"unsupported algorithm: {sig_doc.get('algorithm')}")
    spki_der = base64.b64decode(args.public_key)
    with tempfile.TemporaryDirectory() as tmp:
        pub = pathlib.Path(tmp) / "pub.der"
        sig = pathlib.Path(tmp) / "sig.der"
        pub.write_bytes(spki_der)
        sig.write_bytes(base64.b64decode(sig_doc["signature"]))
        result = subprocess.run(
            ["openssl", "dgst", "-sha256", "-verify", str(pub),
             "-keyform", "DER", "-signature", str(sig), str(index)],
            capture_output=True, text=True)
    print(result.stdout.strip() or result.stderr.strip())
    sys.exit(result.returncode)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)

    p = sub.add_parser("genkey")
    p.add_argument("--key-id", required=True)
    p.add_argument("--private-key", required=True)
    p.set_defaults(func=genkey)

    p = sub.add_parser("sign")
    p.add_argument("--index", default="source/plugins/index.json")
    p.add_argument("--private-key", required=True)
    p.add_argument("--key-id", required=True)
    p.set_defaults(func=sign)

    p = sub.add_parser("verify")
    p.add_argument("--index", default="source/plugins/index.json")
    p.add_argument("--public-key", required=True, help="base64 X.509 SPKI")
    p.set_defaults(func=verify)

    args = parser.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
