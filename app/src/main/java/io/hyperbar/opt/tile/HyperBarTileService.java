package io.hyperbar.opt.tile;

import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.util.Log;
import android.widget.Toast;
import io.hyperbar.opt.R;
import io.hyperbar.opt.core.ConfigModel.Mode;
import io.hyperbar.opt.core.ConfigStore;
import io.hyperbar.opt.core.RuntimeState;

public final class HyperBarTileService extends TileService {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ContentObserver observer = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { if (listening) refresh(); }
    };
    private boolean listening, observing, writing;
    private final Runnable periodic = new Runnable() {
        @Override public void run() { if (listening) { refresh(); main.postDelayed(this, 6000); } }
    };

    @Override public void onStartListening() {
        super.onStartListening();
        if (!listening) {
            listening = true;
            observing = ConfigStore.observeAppSettings(this, observer);
            main.post(periodic);
        }
    }
    @Override public void onStopListening() { stop(); super.onStopListening(); }
    @Override public void onDestroy() { stop(); super.onDestroy(); }
    private void stop() {
        if (!listening) return;
        listening = false;
        main.removeCallbacks(periodic);
        if (observing) {
            observing = false;
            getContentResolver().unregisterContentObserver(observer);
        }
    }
    private static boolean usable(RuntimeState r) {
        return r.activeNow(System.currentTimeMillis()) && !r.foregroundPkg.isEmpty();
    }
    private void refresh() {
        Tile tile;
        try {
            tile = getQsTile();
        } catch (SecurityException e) {
            Log.w("HyperBarOpt", "无法访问快速设置磁贴", e);
            return;
        }
        if (tile == null) return;
        tile.setLabel(getString(R.string.tile_label));
        try {
            RuntimeState r = ConfigStore.runtime(this);
            var c = ConfigStore.read(this).model;
            if (!usable(r)) {
                tile.setState(Tile.STATE_UNAVAILABLE);
                tile.setSubtitle("等待系统框架状态");
            } else {
                Mode mode = c.configuredMode(r.foregroundPkg);
                CharSequence label;
                try { var pm = getPackageManager(); label = pm.getApplicationLabel(pm.getApplicationInfo(r.foregroundPkg, 0)); }
                catch (Exception e) { label = r.foregroundPkg; }
                tile.setState(c.enabled && mode != Mode.AUTO ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
                String status = !c.enabled ? "已停用" : mode == Mode.AUTO ? "自动/" + r.effectiveMode.label
                        : mode == r.effectiveMode ? mode.label : mode.label + "（实际：" + r.effectiveMode.label + "）";
                tile.setSubtitle(label + " · " + status);
            }
        } catch (RuntimeException e) { tile.setState(Tile.STATE_UNAVAILABLE); tile.setSubtitle("状态不可用"); }
        try {
            tile.updateTile();
        } catch (SecurityException e) {
            Log.w("HyperBarOpt", "无法更新快速设置磁贴", e);
        }
    }
    @Override public void onClick() {
        super.onClick();
        if (isLocked() || writing) return;
        RuntimeState r;
        try { r = ConfigStore.runtime(this); } catch (RuntimeException e) { return; }
        if (!usable(r)) { refresh(); return; }
        writing = true;
        var app = getApplicationContext();
        ConfigStore.APP_WRITER.execute(() -> {
            boolean ok;
            try { ok = ConfigStore.mutate(app, c -> c.withMode(r.foregroundPkg, c.configuredMode(r.foregroundPkg).next())); }
            catch (RuntimeException e) { ok = false; }
            boolean saved = ok;
            main.post(() -> {
                writing = false;
                if (!saved) Toast.makeText(app, "无法写入配置，请在应用内授权", Toast.LENGTH_SHORT).show();
                if (listening) refresh();
            });
        });
    }
}
