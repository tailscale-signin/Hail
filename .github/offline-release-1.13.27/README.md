# Public offline signatures for Hail 1.13.27 (64)

This directory adapts the successful Hail 1.13.16 offline publication route from commit `fc9f47199d60fb6ee7fad0f868b6415ffdcdeb6b`. It contains only a public reconstruction program, detached public signatures, and a publisher pinned to the verified main source/run/artifact. No private signing key or password belongs here.

The publisher refuses unresolved pins, unsuccessful or missing required CI gates, mismatched artifacts or APK metadata, changed main, a different signing certificate, existing releases/tags, or draft/public download discrepancies. The private key remains on the authorized local signing host. Android Build Tools 36.0.0 independently verify v1/v2 signatures, certificate, APK identity and 16 KB alignment on the runner before publication.

`reconstruct_signed_apk.py` is unchanged from the proven prior release. It recreates exactly the locally signed APK from the pinned unsigned artifact and public signature recipe and checks that all original application entries and their offsets are unchanged.

Only push the publisher branch after replacing every `UNRESOLVED_` pin with the verified candidate's values and reviewing the public recipe. A failed partial draft is preserved for inspection and is never silently replaced.
