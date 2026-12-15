package au.yehan.wolctl

/**
 * Text the user runs by hand on each target machine.
 *
 * Deliberately written for a terminal ON that machine, not wrapped in `ssh`:
 * sudo needs a TTY to prompt, and pasting an ssh one-liner into a chat or a
 * script silently fails with "a terminal is required to read the password".
 */
object Setup {

    private const val SUDOERS_PATH = "/etc/sudoers.d/wolctl-suspend"

    /** Command to allow key-auth sessions of [Host.sshUser] to suspend, nothing else. */
    fun sudoersCommand(host: Host): String {
        val user = host.sshUser.ifBlank { "<ssh-user>" }
        val rule = "$user ALL=(root) NOPASSWD: /usr/bin/systemctl suspend"
        return "printf '%s\\n' '$MARKER' '$rule' " +
            "| sudo tee $SUDOERS_PATH >/dev/null && " +
            "sudo chmod 440 $SUDOERS_PATH && sudo visudo -c"
    }

    /**
     * How to confirm the grant is exactly one verb. No `-U`: listing another
     * user's privileges is root-only, and this is meant to be run as that user.
     */
    fun sudoersVerifyCommand(host: Host): String = "sudo -n -l | grep suspend"

    fun authorizedKeyLine(publicKey: String): String = "restrict $publicKey"

    private const val MARKER = "# Wake app: passwordless suspend for the phone"
}
