/*
 * What the four home screen widgets have in common (see Widgets): drawn from the saved data at once, then
 * refreshed from the WCP; their buttons come back here as broadcasts (refresh, or an action to run).
 */
package gabrielepunk_77.acp;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

public class WidgetProvider extends AppWidgetProvider {

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        Widgets.updateAll(context);
        PendingResult pending = goAsync();
        Widgets.refresh(context, true, pending::finish);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager, int id, Bundle options) {
        Widgets.updateAll(context); // resized
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (Widgets.ACTION_REFRESH.equals(action)) {
            PendingResult pending = goAsync();
            Widgets.refresh(context, false, pending::finish);
        } else if (Widgets.ACTION_RUN.equals(action)) {
            PendingResult pending = goAsync();
            Widgets.run(context, intent.getStringExtra(Widgets.EXTRA_ACTION), pending::finish);
        } else {
            super.onReceive(context, intent);
        }
    }
}
