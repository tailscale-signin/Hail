# Hail release signing policy

Every full release of this fork must use the existing Hail signing identity.

- Certificate SHA-256: `7a540f2191e3ab467986e728bb280323a1e549ec55f163dd6b81259572fc310e`
- Application ID: `com.aistra.hail`
- Require valid APK v1 and v2 signatures, the matching version and an APK SHA-256 file.

The Android CI publisher verifies the signer before creating a draft. Offline
publishers must run `.github/scripts/verify_release_signer.py` on the signed APK
before creating a draft and again on the downloaded draft asset. Generate new
signatures for each exact APK with the existing private key. Keep the keystore
and passwords in protected signing storage. Never commit them or put them in
release assets. Detached signatures may be published only for their pinned APK.

The release audit workflow checks published full releases and edits. It can also
be run manually with a release tag. GitHub release events can be suppressed for
releases created by the Actions token, so every publisher must perform the
pre-publication check itself.

GitHub permits users with release write access to publish manually. An audit
runs after publication and cannot prevent that action. Restrict release write
access to the approved publisher and trusted maintainers if a repository-wide
guarantee is required. Configure tag rulesets and review access separately.
