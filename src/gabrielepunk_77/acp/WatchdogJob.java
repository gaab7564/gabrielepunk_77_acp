/*
 * Runs every 15 minutes (whenever there is a network): starts the notifications service again if the system ended
 * it, or wakes it so it drops a request that stopped answering (e.g. after the phone slept for a long time).
 */
package gabrielepunk_77.acp;

import android.app.job.JobParameters;
import android.app.job.JobService;

public final class WatchdogJob extends JobService {

    @Override
    public boolean onStartJob(JobParameters params) {
        if (NotifyService.isRunning()) NotifyService.kick();
        else NotifyService.start(this);
        return false; // nothing left running
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
