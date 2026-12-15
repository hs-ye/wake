# Wake

An Android app that wakes machines on your LAN with a Wake-on-LAN magic packet
and suspends them over SSH. One screen, no cloud, no accounts.

## Build and install

Requires JDK 17+ and the Android SDK with platform 36 and build-tools 36.0.0.
Set `JAVA_HOME` and `ANDROID_HOME` (or `sdk.dir` in `local.properties`).

    ./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
    ./deploy.sh                  # build, install and launch over adb
    ./deploy.sh --build-only     # build only

## Set up a host — once per machine

1. **Arm Wake-on-LAN** on the interface and confirm it reports `Wake-on: g`:

       sudo ethtool <iface> | grep -i wake-on

2. **Allow suspend without a password.** An SSH session is not a local "active"
   session, so systemd/polkit refuses `systemctl suspend` over SSH by default.
   Pick one; either grants that single action and nothing else.

   **sudoers** — matches the app's default command `sudo -n systemctl suspend`:

       echo '<user> ALL=(root) NOPASSWD: /usr/bin/systemctl suspend' \
         | sudo tee /etc/sudoers.d/wolctl-suspend
       sudo chmod 440 /etc/sudoers.d/wolctl-suspend
       sudo visudo -c

   **polkit** — install `polkit/49-wolctl-suspend.rules` in
   `/etc/polkit-1/rules.d/` and set that host's suspend command to plain
   `systemctl suspend`.

3. **Trust the app's key.** Open **key** in the app, copy the line, and append it
   to `~/.ssh/authorized_keys` on the host (append — `>` overwrites the file).

The app shows all three for any configured host: tap **setup** on a card and the
sudoers command, key line and check command come out with that host's user
already filled in.

## Use

Tap **+** to add a host: name, MAC, IP, SSH user and port, and the suspend
command. The two hosts present on first launch are **examples** — placeholder
MACs (`02:00:00:00:00:01`/`02`) and user `hs-ye`. Edit them to match your machines.

| Control | Does |
|---|---|
| **Wake** | sends the magic packet, then polls until the host answers |
| **Sleep** | runs the suspend command over SSH, then polls until it stops answering |
| check | is it reachable (TCP on the SSH port, ICMP fallback) |
| test ssh | authenticates and reports the user it logged in as; runs nothing |
| setup | shows the commands this host needs |
| edit | change or remove the host; **reset** in the top bar restores the examples |

Details — protocol, threat model, test results, development notes — are in
[doc/design.md](doc/design.md).
