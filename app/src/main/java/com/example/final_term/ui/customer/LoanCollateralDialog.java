package com.example.final_term.ui.customer;

import android.app.Dialog;
import android.content.pm.PackageManager;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.fragment.app.DialogFragment;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;

import com.example.final_term.BuildConfig;
import com.example.final_term.R;
import com.example.final_term.core.FinalTermApplication;
import com.example.final_term.data.BackendApiClient;
import com.example.final_term.data.ReadSummaryFormatter;
import com.example.final_term.ui.common.ThemedDialogBuilder;
import com.example.final_term.ui.ekyc.EkycDialogFragment;
import com.example.final_term.ui.ekyc.FaceGalleryPicker;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.android.material.button.MaterialButton;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

public final class LoanCollateralDialog extends DialogFragment {
    static final String SUBMITTED = "loan-submitted";
    private static final int MAX_IMAGES = 5;
    private List<Photo> photos;
    private File capture;
    private FaceGalleryPicker picker;
    private ActivityResultLauncher<Uri> camera;
    private ActivityResultLauncher<String> cameraPermission;
    private LinearLayout rows;
    private EditText description;
    private TextView status;
    private MaterialButton take;
    private MaterialButton choose;
    private MaterialButton review;
    private MaterialButton verify;
    private BackendApiClient api;
    private boolean busy;
    private boolean checkingIdentity;

    public static final class Draft extends ViewModel {
        private final List<Photo> photos = new ArrayList<>();
    }

    private static final class Photo {
        final byte[] jpeg;
        String uploadId;

        Photo(byte[] jpeg) { this.jpeg = jpeg; }
    }

    static LoanCollateralDialog create(JSONObject loan, String estimate) {
        LoanCollateralDialog dialog = new LoanCollateralDialog();
        Bundle args = new Bundle();
        args.putString("loan", loan.toString());
        args.putString("estimate", estimate);
        dialog.setArguments(args);
        return dialog;
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        photos = new ViewModelProvider(this).get(Draft.class).photos;
        api = ((FinalTermApplication) requireActivity().getApplication())
                .getAppContainer().getBackendApiClient();
        getChildFragmentManager().setFragmentResultListener("ekyc_status_changed", this,
                (key, result) -> checkIdentity(false));
        if (state != null && state.getString("capture") != null) {
            capture = new File(state.getString("capture"));
        }
        picker = new FaceGalleryPicker(this, jpeg -> {
            deleteCapture();
            if (!active()) return;
            if (photos.size() < MAX_IMAGES) photos.add(new Photo(jpeg));
            status.setText("");
            renderPhotos();
        }, error -> {
            deleteCapture();
            if (active()) status.setText(error);
        });
        camera = registerForActivityResult(new ActivityResultContracts.TakePicture(), saved -> {
            if (saved && capture != null) picker.process(captureUri());
            else deleteCapture();
        });
        cameraPermission = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            if (!active()) return;
            if (granted) takePhoto();
            else status.setText("Bạn có thể chọn ảnh từ thư viện nếu không cấp quyền máy ảnh.");
        });
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle state) {
        super.onSaveInstanceState(state);
        if (capture != null) state.putString("capture", capture.getPath());
        if (description != null) state.putString("description", description.getText().toString());
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(Bundle state) {
        ScrollView scroll = new ScrollView(requireContext());
        LinearLayout content = new LinearLayout(requireContext());
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(4), dp(16), dp(8));
        scroll.addView(content);
        verify = button(content, "Kiểm tra eKYC", this::openEkyc);
        description = new EditText(requireContext());
        description.setHint("Loại tài sản, đặc điểm và vị trí");
        description.setContentDescription("Mô tả tài sản thế chấp");
        description.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        if (state != null) description.setText(state.getString("description"));
        content.addView(description);
        TextView label = new TextView(requireContext());
        label.setText("Thêm 1–5 ảnh tài sản, gồm ảnh toàn cảnh và ảnh chi tiết nếu có.");
        content.addView(label);
        rows = new LinearLayout(requireContext());
        rows.setOrientation(LinearLayout.VERTICAL);
        content.addView(rows);
        take = button(content, "Chụp ảnh", this::takePhoto);
        choose = button(content, "Chọn ảnh từ thư viện", picker::open);
        status = new TextView(requireContext());
        status.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(status);
        review = button(content, "Xem lại hồ sơ", this::review);
        renderPhotos();
        return new ThemedDialogBuilder(requireContext())
                .setTitle("Tài sản thế chấp")
                .setView(scroll)
                .setNegativeButton("Đóng", null)
                .create();
    }

    @Override
    public void onStart() {
        super.onStart();
        checkIdentity(false);
    }

    private MaterialButton button(LinearLayout parent, String label, Runnable action) {
        MaterialButton button = new MaterialButton(requireContext());
        button.setText(label);
        button.setOnClickListener(view -> action.run());
        parent.addView(button);
        return button;
    }

    private void renderPhotos() {
        rows.removeAllViews();
        for (Photo photo : photos) {
            int number = rows.getChildCount() / 2 + 1;
            ImageView preview = new ImageView(requireContext());
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = 4;
            preview.setImageBitmap(BitmapFactory.decodeByteArray(photo.jpeg, 0, photo.jpeg.length, options));
            preview.setContentDescription("Ảnh tài sản " + number);
            rows.addView(preview, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(112)));
            button(rows, "Xóa ảnh " + number, () -> {
                if (busy) return;
                photos.remove(photo);
                renderPhotos();
            });
        }
        take.setEnabled(!busy && photos.size() < MAX_IMAGES);
        choose.setEnabled(!busy && photos.size() < MAX_IMAGES);
    }

    private void takePhoto() {
        if (ContextCompat.checkSelfPermission(requireContext(), android.Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            cameraPermission.launch(android.Manifest.permission.CAMERA);
            return;
        }
        try {
            File directory = new File(requireContext().getCacheDir(), "ekyc-camera");
            Files.createDirectories(directory.toPath());
            capture = File.createTempFile("collateral-", ".jpg", directory);
            camera.launch(captureUri());
        } catch (Exception error) {
            deleteCapture();
            status.setText("Không mở được máy ảnh. Bạn có thể chọn ảnh từ thư viện.");
        }
    }

    private Uri captureUri() {
        return FileProvider.getUriForFile(requireContext(), BuildConfig.APPLICATION_ID + ".ekyc-camera", capture);
    }

    private void deleteCapture() {
        if (capture == null) return;
        capture.delete();
        capture = null;
    }

    private void openEkyc() {
        if (verify.getTag() != null) {
            if (getChildFragmentManager().findFragmentByTag("loan-ekyc") == null) {
                new EkycDialogFragment().show(getChildFragmentManager(), "loan-ekyc");
            }
        } else {
            checkIdentity(false);
        }
    }

    private void checkIdentity(boolean proceed) {
        if (checkingIdentity || busy) return;
        checkingIdentity = true;
        review.setEnabled(false);
        api.get("/loans/eligibility").addOnCompleteListener(task -> {
            checkingIdentity = false;
            if (!active()) return;
            review.setEnabled(true);
            try {
                JSONObject result = response(task);
                boolean verified = result.getBoolean("verified");
                String state = result.optString("status");
                verify.setTag(verified || "VERIFIED".equals(state) ? null : state);
                verify.setText(verified ? "eKYC đã hoàn tất" : "Kiểm tra hoặc thực hiện eKYC");
                verify.setEnabled(!verified);
                if (verified && proceed) showReview();
                if (!verified && proceed) {
                    status.setText("REVIEWING".equals(state) ? "eKYC đang được xem xét."
                            : "Hoàn tất eKYC bằng CCCD và ảnh khuôn mặt để gửi hồ sơ.");
                }
            } catch (Exception error) {
                status.setText("Không kiểm tra được eKYC. Vui lòng thử lại.");
            }
        });
    }

    private void review() {
        String value = description.getText().toString().trim();
        if (value.length() < 3 || value.length() > 500) {
            description.setError("Nhập từ 3 đến 500 ký tự.");
            return;
        }
        if (photos.isEmpty()) {
            status.setText("Thêm ít nhất một ảnh tài sản.");
            return;
        }
        checkIdentity(true);
    }

    private void showReview() throws org.json.JSONException {
        if (photos.isEmpty()) {
            status.setText("Thêm ít nhất một ảnh tài sản.");
            return;
        }
        JSONObject loan = new JSONObject(requireArguments().getString("loan"));
        loan.put("collateral", description.getText().toString().trim());
        String summary = ReadSummaryFormatter.formatCurrency(loan.getLong("amountMinor"), "VND")
                + " · " + loan.getInt("termMonths") + " tháng"
                + "\nTrả góp dự kiến: " + requireArguments().getString("estimate")
                + "\nMục đích: " + loan.getString("purpose")
                + "\nTài sản: " + loan.getString("collateral")
                + "\nẢnh tài sản: " + photos.size();
        new ThemedDialogBuilder(requireContext())
                .setTitle("Xem lại hồ sơ vay")
                .setMessage(summary)
                .setNegativeButton("Chỉnh sửa", null)
                .setPositiveButton("Gửi hồ sơ", (dialog, button) -> submit(loan))
                .show();
    }

    private void submit(JSONObject loan) {
        if (busy) return;
        busy = true;
        setCancelable(false);
        toggleClose(false);
        review.setEnabled(false);
        take.setEnabled(false);
        choose.setEnabled(false);
        description.setEnabled(false);
        status.setText("Đang tải ảnh và gửi hồ sơ…");
        JSONArray ids = new JSONArray();
        Task<JSONArray> uploads = Tasks.forResult(ids);
        for (Photo photo : photos) {
            uploads = uploads.onSuccessTask(ignored -> upload(loan.getString("requestId"), photo)
                    .onSuccessTask(id -> Tasks.forResult(ids.put(id))));
        }
        uploads.onSuccessTask(result -> api.post("/loans/applications", loan.put("photoIds", result).toString()))
                .addOnCompleteListener(task -> {
                    if (!active()) return;
                    try {
                        response(task);
                        getParentFragmentManager().setFragmentResult(SUBMITTED, Bundle.EMPTY);
                        dismissAllowingStateLoss();
                    } catch (Exception error) {
                        if ("INVALID_LOAN_PHOTO".equals(error.getMessage())) {
                            for (Photo photo : photos) photo.uploadId = null;
                        }
                        busy = false;
                        setCancelable(true);
                        toggleClose(true);
                        review.setEnabled(true);
                        description.setEnabled(true);
                        renderPhotos();
                        String code = error.getMessage();
                        if ("LOAN_EKYC_REQUIRED".equals(code)) {
                            status.setText("Vui lòng kiểm tra lại trạng thái eKYC.");
                        } else if ("LOAN_STORAGE_UNAVAILABLE".equals(code)) {
                            status.setText("Dịch vụ lưu ảnh chưa được cấu hình.");
                        } else {
                            status.setText("Không gửi được hồ sơ. Bạn có thể thử lại với các ảnh đã chọn.");
                        }
                    }
                });
    }

    private void toggleClose(boolean enabled) {
        android.view.View close = requireDialog().findViewById(R.id.dialog_negative_button);
        if (close != null) close.setEnabled(enabled);
    }

    private Task<String> upload(String requestId, Photo photo) throws org.json.JSONException {
        if (photo.uploadId != null) return Tasks.forResult(photo.uploadId);
        JSONObject body = new JSONObject().put("requestId", requestId)
                .put("mime", "image/jpeg").put("bytes", photo.jpeg.length);
        return api.post("/loans/collateral/uploads", body.toString()).onSuccessTask(result -> {
            JSONObject ticket = response(Tasks.forResult(result));
            JSONObject target = ticket.getJSONObject("upload");
            return api.uploadToPresignedPost(target.getString("url"), target.getJSONObject("fields"),
                    "image/jpeg", photo.jpeg).onSuccessTask(uploaded -> {
                if (uploaded.statusCode < 200 || uploaded.statusCode >= 300) {
                    throw new IOException("LOAN_UPLOAD_FAILED");
                }
                photo.uploadId = ticket.getString("id");
                return Tasks.forResult(photo.uploadId);
            });
        });
    }

    static JSONObject response(Task<BackendApiClient.Response> task) throws Exception {
        if (!task.isSuccessful() || task.getResult() == null) {
            Exception error = task.getException();
            if (error != null) throw error;
            throw new IOException("LOAN_REQUEST_FAILED");
        }
        BackendApiClient.Response result = task.getResult();
        JSONObject body = new JSONObject(result.body);
        if (result.statusCode < 200 || result.statusCode >= 300) {
            throw new IOException(body.optString("error", "LOAN_REQUEST_FAILED"));
        }
        return body;
    }

    private boolean active() {
        return isAdded() && getDialog() != null && getDialog().isShowing();
    }

    private int dp(int size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }
}
