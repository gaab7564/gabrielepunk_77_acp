/*
 * Refreshes the widgets a few seconds after one of their actions (Widgets.scheduleRefreshes), to show the result.
 */
package gabrielepunk_77.acp;

import android.app.job.JobParameters;
import android.app.job.JobService;

public final class WidgetRefreshJob extends JobService {

    @Override
    public boolean onStartJob(JobParameters params) {
        Widgets.refresh(this, false, () -> jobFinished(params, false));
        return true; // finished in the background
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
