package io.hyperbar.opt.scan;

import android.os.Handler;
import android.os.Looper;
import io.hyperbar.opt.core.ConfigModel.Mode;
import java.util.List;
import java.util.concurrent.CopyOnWriteArraySet;

public final class BatchScanState {
    // A null mode indicates a skipped item. Detail contains the result or the skip reason.
    public record ItemResult(String pkg, String label, Mode mode, boolean keepDefault, String detail) {
        public ItemResult(String pkg, String label, Mode mode, String detail) {
            this(pkg, label, mode, false, detail);
        }
    }
    public interface Listener { void onScanStateChanged(BatchScanState state); }

    public final boolean running, cancelling, detectorClosedCleanly, detectorWasEnabled;
    public final int total, completed, hideBarCount, transparentBgCount, normalCount, keepDefaultCount, skippedCount;
    public final String currentPkg, currentLabel, stageText, error;
    public final List<ItemResult> results;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArraySet<Listener> LISTENERS = new CopyOnWriteArraySet<>();
    private static volatile BatchScanState current = new BatchScanState(false, false, 0, "", "", "", "", true, false, List.of());
    private static BatchScanState pendingSummary;

    BatchScanState(boolean running, boolean cancelling, int total, String pkg, String label, String stage,
                   String error, boolean detectorClosedCleanly, boolean detectorWasEnabled, List<ItemResult> results) {
        this.running = running;
        this.cancelling = cancelling;
        this.total = total;
        currentPkg = pkg;
        currentLabel = label;
        stageText = stage;
        this.error = error;
        this.detectorClosedCleanly = detectorClosedCleanly;
        this.detectorWasEnabled = detectorWasEnabled;
        this.results = List.copyOf(results);
        completed = this.results.size();
        int hide = 0, transparent = 0, normal = 0, keepDefault = 0, skipped = 0;
        for (ItemResult result : this.results) {
            if (result.mode() == null) skipped++;
            else if (result.keepDefault()) keepDefault++;
            else switch (result.mode()) {
                case HIDE_BAR -> hide++;
                case TRANSPARENT_BG -> transparent++;
                default -> normal++;
            }
        }
        hideBarCount = hide;
        transparentBgCount = transparent;
        normalCount = normal;
        keepDefaultCount = keepDefault;
        skippedCount = skipped;
    }

    public static BatchScanState current() { return current; }
    public static void addListener(Listener listener) { LISTENERS.add(listener); }
    public static void removeListener(Listener listener) { LISTENERS.remove(listener); }

    public static synchronized BatchScanState takeSummary() {
        BatchScanState result = pendingSummary;
        pendingSummary = null;
        return result;
    }

    static synchronized void publish(BatchScanState state) {
        current = state;
        if (!state.running) pendingSummary = state;
        else pendingSummary = null;
        MAIN.post(() -> {
            if (current == state) for (Listener listener : LISTENERS) listener.onScanStateChanged(state);
        });
    }
}
