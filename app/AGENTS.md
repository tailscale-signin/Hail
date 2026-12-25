# Android implementation instructions

Inherit root AGENTS.md. Trace UI actions through state, persistence and backend effects. Preserve existing settings, migrations, accessibility and navigation. Test process death, rotation, cancellation, reconnect, concurrent requests and permission denial. Avoid main-thread I/O, unbounded queues, leaked resources and excessive recomposition. Measure startup, memory, jank and battery against comparable baselines; report unmeasured device behavior. Add focused regression tests and run applicable Gradle/CI gates without weakening them.

Verify actual package state per user/profile, single and bulk battery settings, ASUS capability detection, Ultra Durable activation and restoration after exit/reboot/service loss. Preserve safe exemptions and signing identity. Unsupported vendor operations must not appear successful.
