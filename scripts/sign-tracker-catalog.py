#!/usr/bin/env python3
"""Sign a reviewed catalog with explicitly supplied current APK publisher keys.

Requires Python's cryptography package. Never creates keys, discovers credentials,
connects to a network, or modifies the supplied key/certificate/payload files.
"""
import argparse
import base64
import hashlib
import json
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--payload", required=True, type=Path)
    parser.add_argument("--key", required=True, action="append", type=Path,
                        help="Explicit unencrypted PEM/DER PKCS#8 key; repeat for every current APK signer")
    parser.add_argument("--certificate", required=True, action="append", type=Path,
                        help="Matching PEM/DER X.509 certificate, in the same order as --key")
    parser.add_argument("--output", required=True, type=Path, help="New output file (must not exist)")
    args = parser.parse_args()
    if len(args.key) != len(args.certificate) or not 1 <= len(args.key) <= 8:
        parser.error("Provide one certificate for each current signer key (1–8)")

    from cryptography import x509
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import ec, padding, rsa

    payload = args.payload.read_bytes()
    if not 1 <= len(payload) <= 2 * 1024 * 1024:
        parser.error("Payload must be between 1 byte and 2 MiB")
    document = json.loads(payload)
    if (set(document) != {"schema_version", "revision", "source_name", "trackers"}
            or document["schema_version"] != 1
            or type(document["revision"]) is not int or document["revision"] <= 0
            or not isinstance(document["trackers"], list) or not document["trackers"]):
        parser.error("Payload must use catalog schema 1 with a positive, increasing revision")

    signatures = []
    key_ids = set()
    for key_path, certificate_path in zip(args.key, args.certificate):
        # Both paths are explicit. No environment variables, system key stores or key generation.
        key_bytes = key_path.read_bytes()
        cert_bytes = certificate_path.read_bytes()
        key = (serialization.load_pem_private_key(key_bytes, password=None)
               if key_bytes.startswith(b"-----BEGIN")
               else serialization.load_der_private_key(key_bytes, password=None))
        cert = (x509.load_pem_x509_certificate(cert_bytes)
                if cert_bytes.startswith(b"-----BEGIN") else x509.load_der_x509_certificate(cert_bytes))
        def public_bytes(public_key):
            return public_key.public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
        public = public_bytes(key.public_key())
        if public != public_bytes(cert.public_key()):
            parser.error("An explicitly supplied key and certificate do not match")
        key_id = hashlib.sha256(public).hexdigest()
        if key_id in key_ids:
            parser.error("Duplicate signer")
        key_ids.add(key_id)
        if isinstance(key, rsa.RSAPrivateKey):
            signature = key.sign(payload, padding.PKCS1v15(), hashes.SHA256())
        elif isinstance(key, ec.EllipticCurvePrivateKey):
            signature = key.sign(payload, ec.ECDSA(hashes.SHA256()))
        else:
            parser.error("Only RSA and EC publisher keys are supported")
        signatures.append({"key_sha256": key_id, "signature": base64.b64encode(signature).decode("ascii")})

    envelope = {"format": "hail-tracker-catalog-v1", "payload": base64.b64encode(payload).decode("ascii"),
                "signatures": signatures}
    with args.output.open("x", encoding="utf-8") as destination:
        json.dump(envelope, destination, separators=(",", ":"))
        destination.write("\n")
    print(f"Signed catalog revision {document['revision']} with {len(signatures)} explicitly supplied signer(s).")


if __name__ == "__main__":
    main()
