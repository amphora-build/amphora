// oneway: the host never blocks the plugin. Methods are only ever appended.
package build.amphora.plugin;

import build.amphora.plugin.InstallProgress;
import build.amphora.plugin.InstallState;

oneway interface IInstallCallback {
    /** Throttled to <= 4 Hz by the plugin. */
    void onProgress(in InstallProgress p);

    /** Every state transition and the terminal state (DONE carries result, FAILED carries error). */
    void onState(in InstallState s);
}
