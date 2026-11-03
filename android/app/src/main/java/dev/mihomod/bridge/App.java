package dev.mihomod.bridge;

import android.app.Application;

/** Runs in both the UI and the :bridge process. */
public final class App extends Application {
    @Override public void onCreate() {
        super.onCreate();
        Lang.init(this);
    }
}
