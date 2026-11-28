package org.openwave.boxscreen;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The box keeps a new size across restarts, so undo one that was never confirmed. */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) Screen.undoUnconfirmed(context);
    }
}
