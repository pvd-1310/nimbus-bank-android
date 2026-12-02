package com.example.final_term.ui.ekyc;

import android.os.Bundle;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Shared auto-scanning front camera selfie capture used by transfer, top-up and payment flows. */
public final class FaceCamera {
    private static final String TAG = FaceScanDialogFragment.TAG;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private final Fragment fragment;
    private final Consumer<byte[]> captured;
    private final Consumer<String> failed;
    private FragmentManager manager;

    public FaceCamera(Fragment fragment, Consumer<byte[]> captured, Consumer<String> failed) {
        this.fragment = fragment; this.captured = captured; this.failed = failed;
    }

    public void attach() {
        if (fragment.isAdded()) attach(fragment.getParentFragmentManager());
    }

    public void attach(FragmentManager manager) {
        if (!fragment.isAdded()) return;
        this.manager = manager;
        manager.setFragmentResultListener(InAppCameraDialogFragment.RESULT_KEY, fragment,
                (key, result) -> {
                    String path = result.getString(FaceScanDialogFragment.RESULT_PATH);
                    if (path == null) {
                        String error = result.getString(FaceScanDialogFragment.RESULT_ERROR);
                        if (error != null && !error.isEmpty()) failed.accept(error);
                        return;
                    }
                    IO.execute(() -> {
                        try {
                            byte[] bytes = Files.readAllBytes(new File(path).toPath());
                            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> captured.accept(bytes));
                        } catch (IOException e) {
                            new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                                    failed.accept("Không đọc được ảnh. Vui lòng quét lại."));
                        } finally {
                            new File(path).delete();
                        }
                    });
                });
    }
    public void open() {
        if (!fragment.isAdded() || manager == null || manager.isStateSaved()) return;
        if (manager.findFragmentByTag(TAG) != null) return;
        FaceScanDialogFragment.newForTransactionStepUp().show(manager, TAG);
    }
    public void restore(@Nullable Bundle state) { }
    public void save(Bundle state) { }
}
