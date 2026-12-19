# ASUS hybrid firewall

On ASUS devices, open Firewall settings → ASUS hybrid firewall, or use the
ASUS Command Center diagnostics shortcut. The app information dialog also
links to this screen for the current Android user.

## Current capabilities

- Detect Mobile Manager, its version, the declared firewall permission and
  whether Hail holds it. Discover exported, enabled candidate firewall and
  data usage activities that Hail is permitted to start. The launcher is the
  fallback when no candidate is accessible.
- Report the firewall permission declared by the installed service, including
  `com.asus.permission.MANAGE_FIREWALL` on AI2501 firmware.
- From the selected app's ASUS firewall screen, open Android's app network
  settings where available, with App info as a fallback.
- Open Mobile Manager for manual Wi-Fi and cellular configuration where the
  firmware exposes those controls. Candidate activity names are hints and
  their availability does not establish a writable API.
- Show the active network transports and local IPv4/IPv6 address presence.
  These observations do not prove per-app connectivity or enforcement.
- Save manual test notes locally. Notes are cleared when the firmware
  fingerprint or Mobile Manager version changes.
- Preserve the existing Hail UID firewall and its ownership journal.
  Mobile Manager rules are externally managed. Hail does not read, write,
  synchronize, or remove them. No VPN service is created.

Non-ASUS devices retain the existing firewall. Independent LAN, VPN and
transport controls remain unavailable in Hail's UID engine. Metered rules
also apply to Wi-Fi marked as metered.

## Physical qualification

Use a nonessential test app with network access. Record its initial rules in
Mobile Manager and Hail. Change one native transport restriction at a time,
then test connectivity over Wi-Fi and cellular separately. Repeat with an
existing VPN, including Tailscale, and test IPv4 and IPv6 where available.
Check foreground/background transitions, switching networks and reboot.
Restore the original native rules and verify connectivity afterward. Mark
only tests actually completed. A checked box is a user note, not an automated
verification or permission to enable writes.

## Direct integration requirements

A future adapter needs a documented or independently verified firmware-specific
read/write protocol, exact package/UID and Android-user mapping, readback,
transactional restoration and evidence that the native mechanism is
independent of Hail's UID chain. It must preserve external rules and reject
unknown ownership. Shizuku shell UID 2000, root access, a permission name, or
an exported activity alone cannot establish these properties. No proprietary
Binder calls or arbitrary firewall chain writes are issued by this feature.

