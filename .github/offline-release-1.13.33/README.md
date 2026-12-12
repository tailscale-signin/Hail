# Hail v1.13.33 verified offline publication

This publisher uses the established detached-signature route and is pinned to
fully qualified main commit `5a52389e7a255612fd5bd7074ed6ce1119e36703`.
[Main CI run 48920392072, attempt 1](https://github.com/tailscale-signin/Hail/actions/runs/48920392072)
passed all eight build/device gates and release readiness. The normal signing
job was skipped, selecting this existing-key publication route.

The public signatures were prepared from immutable artifact `16594175072`
only after fresh API proof confirmed qualification. Official Android tools
verified the existing certificate, v1/v2 signatures, APK identity and alignment.
[preparation-metadata.json](preparation-metadata.json) records the source,
artifact, output hashes, proof hashes and verification results. No private key
or password is present in these files or required by the publisher.

This publication checkout descends from the exact tested main commit. Pushing
the version-specific publication branch runs the live source/artifact checks,
reconstructs the signed APK, verifies uploaded bytes and publishes the release.
Preparation itself did not publish anything.

## Fixed release identity

| Setting | Value |
| --- | --- |
| Repository | `tailscale-signin/Hail` |
| Version and tag | `1.13.33`, `v1.13.33` |
| Version code | `70` |
| Application ID | `com.aistra.hail` |
| APK name | `Hail-v1.13.33.apk` |
| Publication branch | `release/offline-signature-v1.13.33` |
| Previous public release | `v1.13.32` |
| Previous APK SHA-256 | `4a330b0379dc63f96b3e882a4dbbb558143f3096a180a360c352f4cdf92ce67d` |
| Existing signer SHA-256 | `7a540f2191e3ab467986e728bb280323a1e549ec55f163dd6b81259572fc310e` |
| Android verification tools | Build Tools `36.0.0` |

## Resolved build and signing pins

The assignments in `publish.sh` match `preparation-metadata.json`; do not
substitute a PR build. The following source requirements remain enforced.

| Pin | Required source and check |
| --- | --- |
| `SOURCE_SHA` | Exact 40-character tested main commit; current main must still equal it. |
| `RUN` | Completed successful push run of `.github/workflows/android.yml` on that main SHA. |
| `RUN_ATTEMPT` | Successful attempt number of that exact run. |
| `ARTIFACT` | The immutable ID of its unexpired `Hail-unsigned-release` artifact. |
| `ZIP_SHA` | That artifact's GitHub `sha256:` digest, without the prefix; verify downloaded ZIP against it. |
| `UNSIGNED_SHA` | APK SHA-256, matching the artifact's `SHA256SUMS`, application ID and version metadata. |
| `SIGNED_SHA` | SHA-256 of the APK reconstructed locally from that unsigned APK and its new public signatures. |
| `SIGNED_SIZE` | Exact byte length of that verified reconstructed APK. |
| `CHECKSUM_SHA` | SHA-256 of ASCII `SIGNED_SHA`, two spaces, `Hail-v1.13.33.apk`, and one LF; this file is 84 bytes. |

The required successful jobs are `build_candidate`, `verify`,
`verify_firewall_migration`, `verify_shortcut_controls`,
`verify_shortcut_icon_api_29`, `verify_shortcut_icon_api_30`, `verify_shortcuts`,
`verify_nova`, and `release_readiness`. The normal `publish` job must be
completed with conclusion `skipped`. Confirm the exact job names against the
tested workflow if that workflow changes before release.

The downloaded artifact must contain exactly the APK, `SHA256SUMS` and
`output-metadata.json`. Validate the archive digest, APK checksum and package
identity before any signing operation. Immediately before signing, repeat the
current-main/run/attempt/artifact checks so the key signs only the accepted
green main artifact.

## Local preparation helper

`prepare_signatures.py` performs no network or publication operations. It
requires four fresh raw GitHub API responses collected by the authenticated
connector and saved as JSON objects in a proof directory:

| File | API endpoint |
| --- | --- |
| `main.json` | `repos/tailscale-signin/Hail/git/ref/heads/main` |
| `run.json` | `repos/tailscale-signin/Hail/actions/runs/RUN` |
| `jobs.json` | `repos/tailscale-signin/Hail/actions/runs/RUN/attempts/RUN_ATTEMPT/jobs?per_page=100` |
| `artifact.json` | `repos/tailscale-signin/Hail/actions/artifacts/ARTIFACT` |

If the authenticated connector supports artifact collections but not the
individual artifact endpoint, fetch
`repos/tailscale-signin/Hail/actions/artifacts?per_page=100` and select the one
raw artifact object whose immutable `id` equals `ARTIFACT`. Preserve the full
raw response page, source URL and capture time alongside the proof. Save the
selected object as `artifact.json` without synthesizing or changing fields;
require exactly one matching object. Follow pagination if that ID is not on
the fetched page. A positive exact-ID match does not require enumerating all
unrelated artifacts. The helper's artifact, source, digest and freshness
checks remain unchanged, and the publisher independently verifies the
individual artifact through GitHub's API.

Save the raw response JSON, not the connector's wrapper. If jobs need more
than one page, save an array containing every raw page. The helper checks
`total_count` and rejects truncated proof. Its explicit UTC capture timestamp
must be no more than 15 minutes old. Collect new proof immediately before
invocation: refetch all four API responses, not merely the timestamp. Reusing
old response files with a new timestamp is not fresh proof. Local proof supports API access through the authenticated
connector; the production publisher independently repeats all live checks.

The helper also requires the actual downloaded artifact ZIP, its pinned
digest, the exact extracted APK and its pinned digest, the verified previous
public APK, and the official Build Tools directory. It checks unsigned
APK identity/alignment before key access. Use Python with `cryptography`
installed, OpenSSL, and Android Build Tools 36.0.0; do not enable Python
optimization, because the established reconstructor uses verification asserts.

After all main CI gates have passed and the variables below have been filled
from the approved evidence, the interface is:

```bash
python3 .github/offline-release-1.13.33/prepare_signatures.py \
  --apk "$HAIL_UNSIGNED_APK" \
  --artifact-zip "$HAIL_ARTIFACT_ZIP" \
  --proof-dir "$HAIL_API_PROOF_DIR" \
  --proof-captured-at "$HAIL_PROOF_CAPTURED_AT_UTC" \
  --source-sha "$HAIL_SOURCE_SHA" \
  --run "$HAIL_MAIN_RUN" --attempt "$HAIL_MAIN_ATTEMPT" \
  --artifact "$HAIL_ARTIFACT_ID" \
  --artifact-sha256 "$HAIL_ARTIFACT_SHA256" \
  --unsigned-sha256 "$HAIL_UNSIGNED_SHA256" \
  --keystore "$HAIL_EXISTING_KEYSTORE" \
  --password-env HAIL_KEYSTORE_PASSWORD \
  --previous-apk "$HAIL_PREVIOUS_PUBLIC_APK" \
  --build-tools "$ANDROID_HOME/build-tools/36.0.0" \
  --output-dir "$HAIL_NEW_PUBLIC_OUTPUT_DIR"
```

Only the environment variable's name is a command argument. Its value must
be supplied privately. Alternatively use `--password-fd 3` with a private
inherited descriptor or `--password-prompt` at a terminal. The password is
removed from child verifier environments. Neither key nor password is
serialized, included in output or passed to Android/OpenSSL subprocesses.

The output directory must not already exist. After all checks succeed, the
only persistent outputs are `detached-signatures.json` and
`preparation-metadata.json`; the latter records all build/hash pins, proof-file
hashes, signer and completed verification checks. The reconstructed APK is
temporary. Copy the verified public recipe into this directory and use the
metadata to fill `publish.sh` pins. The helper does not update the publisher,
commit, push, create a draft or publish a release.

## Deterministic signing and reconstruction interface

`reconstruct_signed_apk.py` is byte-for-byte unchanged from the successful
v1.13.32 publisher. It contains no private-key access and performs no network
or publication action. Public recipe fields are exactly:

```json
{
  "unsigned_sha256": "<verified unsigned APK SHA-256>",
  "v1_cms": "<base64 detached CMS signature>",
  "v2_signature": "<base64 RSA signature over the exact v2 signed data>",
  "signed_sha256": "<verified reconstructed APK SHA-256>"
}
```

For local preparation after the gate passes:

1. Load the existing fork PKCS12 key only into local process memory. Obtain the
   password through a protected prompt or a private inherited file descriptor;
   do not put it in command arguments, source code, logs or output. Before
   signing, require a single RSA 4096-bit signing identity whose certificate
   SHA-256 equals the fixed existing fingerprint and the verified previous
   public APK's certificate.
2. Call `v1_documents(unsigned_bytes)` to obtain the exact manifest and `sf`
   bytes. Produce detached binary CMS over `sf`, SHA-256 with the existing
   certificate/key. Exclude signed attributes such as the current signing
   time so the CMS bytes remain deterministic. The private key is never
   serialized; only public CMS bytes enter the recipe.
3. Call `add_v1(unsigned_bytes, cms_bytes)` and `v2_digest(v1_apk_bytes)`.
   Using the reconstruction module's `u32` and `lp` helpers, build the exact
   signed data as:

   ```python
   algorithm = u32(0x0103)
   signed_data = (
       lp(lp(algorithm + lp(v2_digest(v1_apk))))
       + lp(lp(certificate_der))
       + lp(b"")
   )
   ```

4. Sign `signed_data` using the existing RSA key, PKCS#1 v1.5 padding and
   SHA-256. The signature must contain exactly 512 bytes. Store only its
   base64 representation as `v2_signature`.
5. Assemble the same v2 block described by `assemble`, calculate the resulting
   APK SHA-256, fill `signed_sha256`, and run the unchanged reconstruction
   command below. The expected digest is a check, not a bypass. The
   reconstructed output must preserve every original ZIP payload byte and
   header offset and add only the three expected v1 signature entries.
6. Run the official Android verification commands below, verify the previous
   public APK's checksum and signer, then fill the remaining pins. Repeat the
   reconstruction and compare bytes before accepting the recipe.

The fixed DOS timestamp and signature-block layout in the reconstruction
module are part of the deterministic format; do not change them as part of
the version update. The committed public recipe was prepared only after the pinned exact-main
run succeeded. Its completed verification is recorded in
`preparation-metadata.json`.

```bash
python3 .github/offline-release-1.13.33/reconstruct_signed_apk.py \
  verified-unsigned.apk \
  .github/offline-release-1.13.33/detached-signatures.json \
  Hail-v1.13.33.apk

"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify \
  --verbose --print-certs Hail-v1.13.33.apk
"$ANDROID_HOME/build-tools/36.0.0/zipalign" -c -P 16 4 Hail-v1.13.33.apk
"$ANDROID_HOME/build-tools/36.0.0/aapt2" dump badging Hail-v1.13.33.apk
```

Require one matching certificate and successful v1 and v2 verification;
package/version must be `com.aistra.hail`, `1.13.33`, `70`.

## Publication and verification

Pushing the completed version-specific branch triggers
`.github/workflows/publish-offline-1.13.33.yml`, whose command is:

```bash
bash .github/offline-release-1.13.33/publish.sh
```

It uses the existing `github.token` with `contents: write` and `actions: read`.
No signing setting or secret configuration changes are required. Only the
public CMS/v2 signatures and release scripts go to GitHub.

The publisher rechecks exact CI and artifact identity, reconstructs the APK,
verifies official Android signatures/alignment/identity, and validates the
actual previous public release. Current main and latest release must still
match the pins. It refuses to replace an existing release or tag, creates a
draft on the tested commit, then downloads and verifies the draft bytes,
hashes and sizes before publication. It repeats main/tag/draft checks,
publishes, verifies the tag's resolved commit, and downloads the anonymous
public assets for byte comparison and Android signature verification. The
release must also be the latest public full release before success is
reported.

If a draft or release exists after interruption, inspect that exact object
before retrying; this publisher does not overwrite or automatically resume
conflicting state.

## Preparation validation

For future template adaptations, an unresolved `publish.sh` must fail at
`SOURCE_SHA` without network access or release actions. That fail-closed check
passed before these release pins were resolved. Validate shell syntax with `bash -n` and
Python syntax with `ast.parse` (which does not execute the module). Confirm
that the reconstruction source is unchanged from the established version.

Prior successful publication source:
https://github.com/tailscale-signin/Hail/tree/a82b505e3462f6391ab27319c19d1d976c93f7f1/.github/offline-release-1.13.32

Prior successful workflow:
https://github.com/tailscale-signin/Hail/actions/runs/48429763121
