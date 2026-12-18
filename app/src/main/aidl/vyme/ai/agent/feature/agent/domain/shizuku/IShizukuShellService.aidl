// Shizuku UserService interface: runs in the shell (uid 2000) process and executes shell commands on behalf of the App.
// Return Bundle: output(String) command output, exitCode(int) exit code (negative value for timeout/exception).
package vyme.ai.agent.feature.agent.domain.shizuku;

import android.os.Bundle;

interface IShizukuShellService {
    // The destruction entry reserved by Shizuku: the transaction number is fixed (aidl writes 16777114, the server actually calls it as 16777115),
    // Triggered when unbindUserService(remove=true), the implementation should end the process. It cannot be changed.
    void destroy() = 16777114;

    Bundle exec(String command, int timeoutMs) = 1;
}
