package io.github.sirruf.ember.keyboard.ru;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Only a marker: the keyboard looks for receivers of its action; nothing is ever sent here. */
public class PackBroadcastReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {}
}
