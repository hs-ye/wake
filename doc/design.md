# Design notes

Background detail moved out of the [README](../README.md), which is now a quickstart.

## What it does

| Action | Mechanism |
|---|---|
| Wake | Magic packet (6×0xFF + MAC×16 = 102 bytes, UDP) to every interface's subnet broadcast, `255.255.255.255`, and the host address, on ports 9 and 7 |
| Sleep | SSH to the host as the configured user, runs the host's suspend command |
| check | TCP connect on the SSH port, falling back to ICMP |
| test ssh | Authenticates and reports success without running anything |

Wake then polls TCP/22 for up to 90 s, so the button reports "up after 34s"
rather than only confirming a packet left the phone. Sleep polls for the
opposite: it waits until the host stops answering, so a probe that lands inside
the shutdown window cannot be mistaken for "still up".

## Host model

`Host` holds: id, display name, MAC, IP, SSH user, SSH port, suspend command
(default `sudo -n systemctl suspend`). Stored as a JSON array in
`SharedPreferences`, edited in the app, and restored to the built-in examples by
"reset" in the top bar.

The two built-in entries use placeholder MACs (`02:00:00:00:00:01` and
`02:00:00:00:00:02` — the `02:` prefix marks a locally administered address, so
these cannot collide with a real NIC) and a stand-in SSH user. They are examples,
not defaults anyone should expect to work.

## Security model

- **Identity**: Ed25519 keypair generated on the device at first launch. The
  private half is stored encrypted with AES-256-GCM under a key that lives in the
  Android Keystore and never leaves it. Nothing secret is compiled into the APK.
- **Authorisation**: the public key is pasted into `authorized_keys` on each host.
  Shown in the app under "key", with a copy button and its SHA-256 fingerprint
  (computed over the SSH wire blob, so it matches `ssh-keygen -lf`). Restrict it
  with `restrict,command="systemctl suspend"` if the key should never do anything
  else — it then cannot be reused for "test ssh".
- **Host verification**: trust-on-first-use. The first connection records the
  host key fingerprint; a later mismatch fails closed instead of being ignored.
  Regenerating the app key clears the stored fingerprints.
- **Suspend privilege**: `systemctl suspend` over SSH is *not* authorised by
  default. The polkit policy is `allow_active=yes`,
  `allow_inactive=auth_admin_keep`, and a remote session never counts as active
  (polkit requires an attached seat), so it falls to `auth_admin` and asks for a
  password — impossible for an unattended key-auth session. Two equally narrow
  fixes, pick one:

  **sudoers** — app runs `sudo -n systemctl suspend`, root bypasses polkit:

      echo '<user> ALL=(root) NOPASSWD: /usr/bin/systemctl suspend' \
        | sudo tee /etc/sudoers.d/wolctl-suspend
      sudo chmod 440 /etc/sudoers.d/wolctl-suspend
      sudo visudo -c

  **polkit** — app runs plain `systemctl suspend`, no sudo involved; install
  `polkit/49-wolctl-suspend.rules` instead. Not needed if using sudoers.

  Both grant exactly one action. A bare `NOPASSWD: /usr/bin/systemctl` would also
  permit poweroff, reboot and halt, so the argument matters. Note that a
  `NOPASSWD` rule without a password prompt means the security boundary is
  "whoever holds a key that authenticates as that user".

- Cleartext is unavoidable for WoL (the machine is off, nothing can negotiate),
  and SSH is used rather than anything custom for the privileged action.
- The app is LAN-only: magic packets do not cross routers, and SSH to a host's
  LAN address needs a VPN that routes into that subnet.

## Host-side setup in full

The app generates the key line and sudoers command per host (tap **setup** on a
card). For reference:

1. Wake-on-LAN armed and persistent across reboots. Check with
   `sudo ethtool <iface> | grep -i wake-on` — you want `Wake-on: g`. If not:

       sudo ethtool -s <iface> wol g

   That does not survive a reboot. Make it persistent with a systemd unit or
   NetworkManager dispatcher script; the interface name and MAC must match.

2. Passwordless sudo for the one command (see above).

   Verify without suspending: `sudo -n -l | grep suspend` lists the rule, and
   `sudo -n systemctl poweroff` must still be refused.

3. Append the app's public key to `~/.ssh/authorized_keys` (never `>` it, which
   overwrites), then `chmod 600` it.

## Verified

Full round trip on device (vivo X Fold 3, `V2303A`, Android 16 / API 36),
debug builds. Values shown with the repo's placeholder user.

| Step | App reports | Independent check |
|---|---|---|
| Sleep | `asleep — asleep after 6s` | 100% packet loss, port 22 closed |
| Wake | `awake — up after 6s` | ICMP + SSH answering 7–8 s after tap |
| test ssh | `authenticated as hs-ye@192.168.1.100` | key with `restrict` in authorized_keys |
| Wake on an up host | `already up` | no packet sent |
| Add host | persisted, survives force-stop | prefs file inspected |
| Remove host | gone from prefs | only the two examples left |
| Generated sudoers command | — | `bash -n` accepts it; its `printf` half emits the comment plus the rule line |

Other checks:

- Wake-on-LAN was also proven outside the app: a hand-built 102-byte packet from
  another machine woke the target in 5 s.
- The polkit denial was reproduced directly: `systemctl suspend` over SSH returns
  `Failed to suspend system via logind: Interactive authentication required`.
- Fingerprint in the app matches `ssh-keygen -lf` byte for byte — it hashes the
  SSH wire blob, not the raw 32-byte key. Hashing the raw bytes produces a
  different string and was the first (wrong) implementation.
- One machine was deliberately never suspended during testing: it hosted the
  session driving the tests.

## Android/SSH gotchas hit during development

- **Android's stub "BC" provider** has no Ed25519 and occupies the name, so
  `Security.addProvider(BouncyCastleProvider())` silently does nothing. Evict it
  first (`Security.removeProvider("BC")`, then `insertProviderAt(..., 1)`).
- **Once real BC is first, it hijacks `AES/GCM`** and NPEs on Android Keystore keys
  (opaque, hardware-backed). Pin the cipher to `AndroidKeyStoreBCWorkaround`.
- **Keystore rejects caller-supplied IVs for encryption** unless
  `setRandomizedEncryptionRequired(false)`; let it pick the IV and read `cipher.iv`.
- **KeyProvider is an interface** in sshj 0.50, not an abstract class, and
  `connect()` takes no timeout argument.
- **vivo/OriginOS blocks `adb install`** with
  `INSTALL_FAILED_ABORTED: User rejected permissions` when the screen is off or
  locked; `pm install` from a shell hits the same gate. Developer options →
  "Install via USB" removes it for Wi-Fi adb too. With it off, the install can
  also hang on a full-screen "Security Care" interstitial waiting for a tap
  rather than failing fast.
- **Wireless debugging port changes** whenever it is toggled or the phone reboots;
  the pairing key persists, so scanning the ephemeral range and reconnecting is
  enough (avahi/mDNS found nothing).
- **Foldables need file-based screencap**: `adb exec-out screencap -p` emits a
  multi-display warning before the PNG, corrupting it. Use
  `screencap -p /sdcard/x.png` + `adb pull`.
- **`adb install` can hang after succeeding** — the package lands but the command
  never returns. Check `adb shell dumpsys package <id> | grep lastUpdateTime`
  rather than trusting the exit status.

## Testing the UI over adb

`adb shell input tap` takes device pixels and a tap a few pixels off silently
misses. Read exact bounds from the accessibility tree instead:

    adb shell uiautomator dump /sdcard/ui.xml && adb pull /sdcard/ui.xml
    # grep text="..." and bounds="[x1,y1][x2,y2]", tap the centre

For text fields: tap the first field, type, then `KEYCODE_TAB` to advance focus.
The IME covers the lower fields, so tapping them while it is open lands on a key
and appends to the field already focused. `KEYCODE_BACK` hides the IME before the
dialog sees it.

## Limitations / not done

- No discovery: MAC and IP are typed by hand.
- No Wake-on-LAN over the internet, no VLAN/broadcast forwarding beyond what the
  phone's current network provides.
- Package id is `au.yehan.wolctl`; address by that if reporting issues.
- Release builds are untested — only `assembleDebug` has been run.
