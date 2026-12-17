# Publisher-signed offline SDK catalogs

Privacy labels and scanning → **Import signed SDK catalog** opens Android's document picker. Hail reads only the selected file. No URL, network polling, VPN, new app permission, or private-key discovery is involved. Import does not enable automatic scanning or automatic firewall rules.

## Trust and recovery

The verifier trusts the public keys in the **currently installed Hail APK signing certificates**. API 28+ uses `apkContentsSigners`, excluding historical signing lineage. A multi-signed APK requires a valid signature from **every** current signer. Extra, duplicate, missing and foreign signers are rejected. A certificate embedded in a document cannot become trusted. The format supports current RSA and EC APK publisher keys with SHA-256; other algorithms fail closed.

Verification precedes parsing the definitions. The envelope is limited to 3 MiB and its decoded payload to 2 MiB. The schema rejects unknown fields, duplicate IDs, unsupported versions, noninteger revisions, oversized lists, executable/regular-expression matches, and non-HTTP(S) SDK website links. Definitions identify literal package/class names only.

The accepted revision must be strictly greater than every previously accepted import. The active signed document, previous signed document and revision floor are written together using Android `AtomicFile`, inside installation-local, non-backed-up storage. An interrupted replacement retains the prior state. If active data cannot be verified, the previous still-trusted catalog is used; otherwise bundled data remains available. Recovery never lowers the saved revision floor. A corrupt revision archive blocks further imports instead of silently permitting rollback. Uninstalling/clearing all app data starts a new installation and therefore clears that installation-local floor.

The selected import and its result live in a retained ViewModel using only application context. Configuration recreation reattaches to that task, so it neither reimports an already committed document nor replaces its result with a rollback rejection. Saved Activity state cannot overwrite a retained in-flight or terminal result. Catalog data remains protected by the atomic archive during process death.

An APK signing-key rotation does **not** automatically trust a historical signer's catalog. The catalog must be signed by the current installed APK publisher keys; Hail otherwise falls back to its bundled definitions. Publishers must preserve increasing catalog revisions across their own release/signing rotations.

## Payload and publisher utility

Schema 1 is a complete replacement catalog, not an instruction patch:

```json
{
  "schema_version": 1,
  "revision": 1,
  "source_name": "Hail publisher catalog",
  "trackers": [
    {
      "id": 1,
      "name": "Example SDK",
      "categories": ["Analytics"],
      "website": "https://example.test/sdk",
      "source": "Reviewed upstream definition",
      "is_tracker": true,
      "signatures": ["com.example.sdk"],
      "component_signatures": []
    }
  ]
}
```

`source` and `website` are optional; the other displayed fields are required. IDs are unique nonnegative 32-bit integers. There must be 1–10,000 definitions, at most 128 code signatures and 128 component signatures per definition, and at most 50,000 signatures in total. Literal signatures must be 4–256 characters, matching the scanner's supported lower bound; JSON nesting is bounded before recursive parsing. Categories describe packaged code; they do not assert observed traffic or malicious behavior.

The publisher can run `scripts/sign-tracker-catalog.py --payload reviewed.json --key explicitly-provided.pk8 --certificate current-publisher.pem --output catalog.json`. This requires Python's `cryptography` package. Repeat `--key` and `--certificate` in matching order for every current APK signer. Input keys/certificates are read-only; the script never generates keys, reads environment credentials, searches keystores, or contacts a network. The output path must not already exist. The utility accepts unencrypted PEM/DER private keys explicitly supplied by the publisher; do not put release keys in this repository.

The envelope is `{"format":"hail-tracker-catalog-v1","payload":"<standard padded Base64 of exact UTF-8 payload bytes>","signatures":[{"key_sha256":"<lowercase SHA-256 of public-key SPKI DER>","signature":"<standard padded Base64>"}]}`. RSA uses PKCS#1 v1.5 SHA-256; EC uses ECDSA SHA-256. The signed bytes are exactly the decoded payload; whitespace changes require a new signature.

## Scanning behavior and validation

Each scan captures one immutable catalog tuple containing definitions, signature index and SHA-256 identity. Import invalidates all visible cached results and all in-flight/pending generations. Disk entries include the catalog fingerprint and cannot be reused with a changed catalog. Automatic rescanning follows the user's existing setting; explicit rescanning always remains available. Catalog changes cannot create an “SDK added by app update” claim because update history requires the same catalog identity.

`SignedTrackerCatalogTest` exercises tampering, untrusted/missing/extra signers, multi-signers, malformed schema, unsafe match/website fields, size bounds, rollback, previous-data recovery, corrupt floors and interrupted atomic transactions. `TrackerCatalogImportTaskTest` covers observer recreation during commit, completion without an observer, retained rejection and restoration without reopening the document; these are focused host task tests, not an executed Android rotation test. `SignedCatalogScanTest` is an Android instrumentation test using an isolated generated test key and an already-verified test registry tuple: it scans only the test APK, switches the catalog, and verifies that cached labels cannot be reused or reported as an APK update. It does not change production trust or test another app's packets.
