# Public offline signatures for Hail 1.13.29 (66)

This release uses the existing Hail signing certificate and the public reconstruction protocol used for 1.13.28. This directory contains only public signatures and release verification code. The signing key and its recovery material remain outside the repository.

## Exact candidate

| Input | Value |
| --- | --- |
| Source commit | `f38ec8f18d0e4da715acb9b7eefc099066873cdc` |
| Android CI run | `47731644855`, attempt `1` |
| Unsigned release artifact | `16023105903` |
| Artifact ZIP SHA-256 | `2d23c214d25200b75d1145f80d14badbb79206d49f0894d1deae55798810b5a6` |
| Unsigned APK SHA-256 | `8be3150aa16d4b89f0cd1c12ce2364cfe6bfd753aa257ee7c1b9663e6441ac1c` |
| Signed APK SHA-256 | `3d98dbe058301fb8ce7f45f1c13febe5acdaca205d72491038cdf3314b4fc178` |
| Signed APK size | `11105416` bytes |
| Signing certificate SHA-256 | `7a540f2191e3ab467986e728bb280323a1e549ec55f163dd6b81259572fc310e` |

The application is `com.aistra.hail`, version `1.13.29`, version code `66`.

## Publication requirements

The publisher requires the source to remain current main and verifies the exact successful main-push CI run and attempt, all eight required CI gates, and release readiness. It checks the immutable artifact identity, digest and expiration, the original APK checksum and metadata, unchanged application entries, and the exact reconstructed APK size and checksum.

Official Android Build Tools 36.0.0 independently verifies v1 and v2 signatures, the sole signing certificate, APK identity and ZIP alignment. The signer is also compared against the actual public 1.13.28 APK. The reconstruction code is unchanged from the proven 1.13.28 publisher; its SHA-256 is `998997a132f4fc5dac282272888b836d0a7611b2e6ea79d7701f3fbc6ef10242`.

Publication rejects any existing release or conflicting tag. The draft is tracked by its immutable release ID and must contain exactly the APK and checksum with the expected sizes and digests. Both draft downloads are compared byte for byte with the verified artifacts. The publisher checks main again, reserves the source tag atomically, and verifies the tag points to the source before publication.

Finally, both public assets are downloaded without authentication, compared byte for byte and checked again for checksum, Android signatures, package/version and alignment. Success is reported only after those checks pass. Any partial failed draft or tag is preserved for inspection rather than silently replaced.

Publication branch: `release/offline-signature-v1.13.29`.
