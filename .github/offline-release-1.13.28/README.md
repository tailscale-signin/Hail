# Public offline signatures for Hail 1.13.28 (65)

This release uses the existing Hail signing certificate and the public reconstruction protocol used for 1.13.27. This directory contains only public signatures and release verification code. The signing key and its recovery material remain outside the repository.

## Exact candidate

| Input | Value |
| --- | --- |
| Source commit | `000298d590e8b2bd9a263478ff0210b2aad68ab4` |
| Android CI run | `47700542810`, attempt `1` |
| Unsigned release artifact | `16009097111` |
| Artifact ZIP SHA-256 | `ef2321b23f0927a37b4ab94776e64b6d45173d708d66fcad822063302b729867` |
| Unsigned APK SHA-256 | `2736b7da7f92655344ad464918a0129799e9317723295b7104016b0c5dfb49fb` |
| Signed APK SHA-256 | `a79a1b7fe432006e1f88299fac5e838765c2e6de0c1119660be2ff9c012d4b26` |
| Signed APK size | `10931638` bytes |
| Signing certificate SHA-256 | `7a540f2191e3ab467986e728bb280323a1e549ec55f163dd6b81259572fc310e` |

The application is `com.aistra.hail`, version `1.13.28`, version code `65`.

## Publication requirements

The publisher requires the source to remain current main and verifies the exact successful main-push CI run and attempt, all eight required CI gates, and release readiness. It checks the immutable artifact identity, digest and expiration, the original APK checksum and metadata, unchanged application entries, and the exact reconstructed APK size and checksum.

Official Android Build Tools 36.0.0 independently verifies v1 and v2 signatures, the sole signing certificate, APK identity and ZIP alignment. The signer is also compared against the actual public 1.13.27 APK. The reconstruction code is unchanged from the proven 1.13.27 publisher; its SHA-256 is `998997a132f4fc5dac282272888b836d0a7611b2e6ea79d7701f3fbc6ef10242`.

Publication rejects any existing release or conflicting tag. The draft is tracked by its immutable release ID and must contain exactly the APK and checksum with the expected sizes and digests. Both draft downloads are compared byte for byte with the verified artifacts. The publisher checks main again, reserves the source tag atomically, and verifies the tag points to the source before publication.

Finally, both public assets are downloaded without authentication, compared byte for byte and checked again for checksum, Android signatures, package/version and alignment. Success is reported only after those checks pass. Any partial failed draft or tag is preserved for inspection rather than silently replaced.

Publication branch: `release/offline-signature-v1.13.28`.
