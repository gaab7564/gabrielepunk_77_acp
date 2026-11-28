/*
 * Starts the notifications service after the phone starts and after the app is updated (Android delivers these
 * two broadcasts only from the system, and allows starting the service from them).
 */
package gabrielepunk_77.acp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class StartReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            NotifyService.start(context);
        }
    }
}
