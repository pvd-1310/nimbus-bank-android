package com.example.final_term.ui.customer;

import android.Manifest;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.view.ViewCompat;
import androidx.fragment.app.DialogFragment;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;

import com.example.final_term.BuildConfig;
import com.example.final_term.R;
import com.example.final_term.core.FinalTermApplication;
import com.example.final_term.data.BackendApiClient;
import com.example.final_term.data.ReadSummaryFormatter;
import com.example.final_term.ui.common.FullscreenInsets;
import com.example.final_term.ui.common.TransactionLoadingOverlay;
import com.example.final_term.ui.ekyc.EkycDialogFragment;
import com.example.final_term.ui.ekyc.FaceCamera;
import com.example.final_term.ui.ekyc.FaceGalleryPicker;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

public final class LoanCollateralDialog extends DialogFragment {
    static final String SUBMITTED = "loan-submitted";
    static final String PENDING_EXISTS = "loan-pending-exists";
    private static final int MAX_IMAGES = 5;
    private static final int[] TERMS = {12, 24, 36, 60};
    private static final String[] FREQUENCIES = {"MONTHLY", "BIWEEKLY"};
    private static final String EKYC_TAG = "loan-ekyc";

    private enum Step { FACE, ASSET, REVIEW, DONE }

    public static final class Draft extends ViewModel {
        private final String requestId = UUID.randomUUID().toString();
        private final List<Photo> photos = new ArrayList<>();
        private Step step = Step.FACE;
        private Step afterFace = Step.ASSET;
        private String description = "";
        private String amount = "";
        private String purpose = "";
        private int term = 1;
        private int frequency;
        private int rateBps = -1;
        private boolean matched;
        private boolean needsEkyc;
        private boolean autoScanPending = true;
        private String message = "";
        private Task<FaceGalleryPicker.Images> photoImport;
        private Task<BackendApiClient.Response> faceMatch;
        private Task<BackendApiClient.Response> submission;
    }

    private static final class Photo {
        final byte[] jpeg;
        final Bitmap thumbnail;
        String uploadId;

        Photo(byte[] jpeg) {
            this.jpeg = jpeg;
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = 4;
            thumbnail = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, options);
        }
    }

    private final FaceCamera faceCamera = new FaceCamera(this, this::verifyFace, this::setMessage);
    private Draft draft;
    private BackendApiClient api;
    private File capture;
    private FaceGalleryPicker picker;
    private ActivityResultLauncher<Uri> camera;
    private ActivityResultLauncher<String> cameraPermission;
    private ScrollView scroll;
    private LinearLayout content;
    private LinearLayout screen;
    private LinearLayout actions;
    private View processing;
    private TransactionLoadingOverlay loadingOverlay;
    private TextView progress;
    private ImageButton back;
    private TextView status;
    private TextView photoCount;
    private LinearLayout photosRow;
    private MaterialButton take;
    private MaterialButton choose;
    private TextView estimate;
    private Task<FaceGalleryPicker.Images> watchedPhotoImport;
    private Task<BackendApiClient.Response> watchedFace;
    private Task<BackendApiClient.Response> watchedSubmission;
    private boolean checkingEligibility;
    private boolean loadingRate;
    private boolean insetsApplied;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        setStyle(STYLE_NO_TITLE, R.style.Theme_Final_term);
        draft = new ViewModelProvider(this).get(Draft.class);
        api = ((FinalTermApplication) requireActivity().getApplication())
                .getAppContainer().getBackendApiClient();
        faceCamera.attach(getChildFragmentManager());
        getChildFragmentManager().setFragmentResultListener("ekyc_status_changed", this, (key, result) -> {
            if (draft.step != Step.FACE) return;
            draft.needsEkyc = false;
            draft.message = "";
            if (active()) render();
        });
        if (state != null && state.getString("capture") != null) {
            capture = new File(state.getString("capture"));
        }
        picker = new FaceGalleryPicker(this, MAX_IMAGES, this::importPhotos);
        camera = registerForActivityResult(new ActivityResultContracts.TakePicture(), saved -> {
            if (saved && capture != null && draft.step == Step.ASSET) importPhotos(List.of(captureUri()));
            else deleteCapture();
        });
        cameraPermission = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            if (draft.step != Step.ASSET) return;
            if (granted) takePhoto();
            else setMessage("Bạn có thể tải ảnh từ thư viện nếu không cấp quyền máy ảnh.");
        });
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle state) {
        super.onSaveInstanceState(state);
        if (capture != null) state.putString("capture", capture.getPath());
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle state) {
        FrameLayout root = new FrameLayout(requireContext());
        root.setBackgroundResource(R.drawable.background_gradient);
        screen = column();
        screen.setFocusableInTouchMode(true);
        root.addView(screen, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout bar = new LinearLayout(requireContext());
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(20), dp(4), dp(20), dp(4));
        back = new ImageButton(requireContext());
        back.setBackgroundResource(R.drawable.circle_action_button);
        back.setColorFilter(color(R.color.ink));
        back.setPadding(dp(12), dp(12), dp(12), dp(12));
        back.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        back.setOnClickListener(view -> goBack());
        bar.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView title = text("Đăng ký vay", 18, R.color.ink, true);
        title.setGravity(Gravity.CENTER);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        progress = text("", 13, R.color.navy, true);
        progress.setGravity(Gravity.CENTER);
        bar.addView(progress, new LinearLayout.LayoutParams(dp(48), -2));
        screen.addView(bar);

        scroll = new ScrollView(requireContext());
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        content = column();
        content.setPadding(dp(20), dp(8), dp(20), dp(16));
        scroll.addView(content);
        screen.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        actions = column();
        actions.setPadding(dp(20), 0, dp(20), dp(16));
        screen.addView(actions);
        processing = inflater.inflate(R.layout.view_transaction_processing_overlay, root, false);
        processing.setFocusableInTouchMode(true);
        root.addView(processing);
        loadingOverlay = new TransactionLoadingOverlay(processing, screen);
        screen.requestFocus();
        render();
        return root;
    }

    @Override
    public void onStart() {
        super.onStart();
        Window window = requireDialog().getWindow();
        if (window != null && getView() != null && !insetsApplied) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            FullscreenInsets.apply(window, getView(), actions);
            insetsApplied = true;
        }
        requireDialog().setOnKeyListener((dialog, key, event) -> {
            if (key != KeyEvent.KEYCODE_BACK || draft.step == Step.FACE || draft.step == Step.DONE) return false;
            if (event.getAction() == KeyEvent.ACTION_UP) {
                if (keyboardVisible()) hideKeyboard();
                else if (!waiting()) goBack();
            }
            return true;
        });
        watchFace();
        watchPhotoImport();
        watchSubmission();
        if (draft.step == Step.REVIEW) loadRate();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (draft.step == Step.FACE && draft.autoScanPending) startFace();
    }

    @Override
    public void onDestroyView() {
        if (loadingOverlay != null) loadingOverlay.release();
        loadingOverlay = null;
        processing = null;
        screen = null;
        actions = null;
        super.onDestroyView();
        insetsApplied = false;
        content = null;
        status = null;
        estimate = null;
        watchedPhotoImport = null;
        watchedFace = null;
        watchedSubmission = null;
    }

    private void render() {
        content.removeAllViews();
        actions.removeAllViews();
        status = null;
        estimate = null;
        renderProgress();
        boolean canGoBack = draft.step == Step.ASSET || draft.step == Step.REVIEW;
        back.setImageResource(canGoBack ? R.drawable.ic_arrow_back : R.drawable.ic_close);
        back.setContentDescription(canGoBack ? "Quay lại" : "Đóng");
        switch (draft.step) {
            case FACE:
                renderFace();
                break;
            case ASSET:
                renderAsset();
                break;
            case REVIEW:
                renderReview();
                break;
            case DONE:
                heading("Hồ sơ đã gửi và đang chờ thẩm định");
                action(actions, "Xong", true, this::dismiss);
                break;
        }
        updateWaiting();
    }

    private void renderProgress() {
        progress.setVisibility(draft.step == Step.DONE ? View.INVISIBLE : View.VISIBLE);
        int current = draft.step.ordinal() + 1;
        progress.setText(current + "/3");
        progress.setContentDescription("Bước " + current + " trên 3");
    }

    private void renderFace() {
        heading("Xác thực khuôn mặt");
        if (draft.autoScanPending || draft.faceMatch != null) return;
        addStatus();
        if (draft.needsEkyc) action(actions, "Đến eKYC", true, this::openEkyc);
        String label = draft.needsEkyc ? "Kiểm tra lại" : draft.matched ? "Tiếp tục" : "Thử xác thực lại";
        action(actions, label, !draft.needsEkyc, this::startFace);
    }

    private void renderAsset() {
        heading("Tài sản thế chấp");
        LinearLayout details = panel(content, 16);
        TextInputEditText field = input(details, "Mô tả tài sản", "Ví dụ: Nhà 2 tầng, diện tích 80 m²", draft.description, 500,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE, value -> draft.description = value);
        field.setMinLines(3);
        field.setMaxLines(5);
        field.setGravity(Gravity.TOP);
        photoCount = text("", 14, R.color.ink, true);
        photoCount.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout evidence = panel(content, 12);
        add(evidence, photoCount, 0);
        LinearLayout options = new LinearLayout(requireContext());
        add(evidence, options, 10);
        take = photoAction(options, "Chụp ảnh", () -> {
            hideKeyboard();
            takePhoto();
        });
        choose = photoAction(options, "Tải ảnh lên", () -> {
            hideKeyboard();
            picker.open(MAX_IMAGES - draft.photos.size());
        });
        photosRow = photoStrip(evidence);
        updatePhotos();
        addStatus();
        action(actions, "Tiếp tục", true, () -> {
            if (draft.description.trim().length() < 3) {
                field.setError("Nhập ít nhất 3 ký tự.");
                field.requestFocus();
                FullscreenInsets.revealFocusedView(screen);
            } else if (draft.photos.isEmpty()) {
                setMessage("Thêm ít nhất một ảnh tài sản để tiếp tục.");
                revealStatus();
            } else {
                moveTo(Step.REVIEW, "");
            }
        });
    }

    private void renderReview() {
        heading("Xác nhận hồ sơ");
        LinearLayout terms = panel(content, 14);
        add(terms, text("Thông tin khoản vay", 16, R.color.ink, true), 0);
        TextInputEditText amount = input(terms, "Số tiền vay (₫)", "Từ 10.000.000 ₫", draft.amount, 10, InputType.TYPE_CLASS_NUMBER, value -> {
            draft.amount = value;
            updateEstimate();
        });
        addSpinner(terms, "Kỳ hạn", new String[]{"12 tháng", "24 tháng", "36 tháng", "60 tháng"}, draft.term, value -> {
            draft.term = value;
            updateEstimate();
        });
        addSpinner(terms, "Chu kỳ trả góp", new String[]{"Hàng tháng", "2 tuần/lần"}, draft.frequency, value -> {
            draft.frequency = value;
            updateEstimate();
        });
        TextInputEditText purpose = input(terms, "Mục đích vay", "Ví dụ: Sửa nhà", draft.purpose, 200,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, value -> draft.purpose = value);
        amount.setId(View.generateViewId());
        purpose.setId(View.generateViewId());
        amount.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        amount.setNextFocusForwardId(purpose.getId());
        estimate = text("", 13, R.color.ink_muted, false);
        add(terms, estimate, 10);
        updateEstimate();

        LinearLayout collateral = panel(content, 12);
        LinearLayout row = new LinearLayout(requireContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(text("Tài sản thế chấp", 16, R.color.ink, true), new LinearLayout.LayoutParams(0, -2, 1));
        MaterialButton edit = button("Chỉnh sửa", false, () -> moveTo(Step.ASSET, ""));
        row.addView(edit);
        add(collateral, row, 0);
        add(collateral, text(draft.description.trim(), 14, R.color.ink_muted, false), 2);
        renderPhotos(photoStrip(collateral), false);
        addStatus();
        action(actions, "Gửi hồ sơ vay", true, () -> {
            long value = amountValue();
            if (value < 10_000_000L || value > 5_000_000_000L) {
                amount.setError("Nhập số tiền từ 10 triệu đến 5 tỷ đồng.");
                amount.requestFocus();
                FullscreenInsets.revealFocusedView(screen);
            } else if (draft.purpose.trim().length() < 2) {
                purpose.setError("Nhập ít nhất 2 ký tự.");
                purpose.requestFocus();
                FullscreenInsets.revealFocusedView(screen);
            } else {
                submit(value);
            }
        });
    }

    private void startFace() {
        if (!isResumed() || busy() || checkingEligibility) return;
        if (draft.matched) {
            moveTo(draft.afterFace, "");
            return;
        }
        checkingEligibility = true;
        draft.autoScanPending = true;
        draft.message = "";
        render();
        api.get("/loans/eligibility").addOnCompleteListener(task -> {
            checkingEligibility = false;
            if (!active() || !isResumed() || getChildFragmentManager().isStateSaved()
                    || draft.step != Step.FACE) return;
            draft.autoScanPending = false;
            try {
                JSONObject result = response(task);
                boolean eligible = result.getBoolean("verified");
                String state = result.optString("status");
                draft.needsEkyc = !eligible && !"VERIFIED".equals(state);
                draft.message = eligible ? "" : eligibilityMessage(state);
                render();
                if (eligible) faceCamera.open();
            } catch (Exception error) {
                if (redirectIfPending(error)) return;
                draft.message = "Không kiểm tra được eKYC. Vui lòng thử lại.";
                render();
            }
        });
    }

    private String eligibilityMessage(String state) {
        switch (state) {
            case "REVIEWING":
                return "eKYC của bạn đang chờ duyệt.";
            case "VERIFIED":
                return "Khoản vay cần eKYC đầy đủ. Vào Hồ sơ để cập nhật eKYC nếu bạn mới đăng ký khuôn mặt.";
            default:
                return "Bạn cần hoàn tất eKYC bằng CCCD và ảnh khuôn mặt trước khi đăng ký vay.";
        }
    }

    private void openEkyc() {
        var manager = getChildFragmentManager();
        if (!manager.isStateSaved() && manager.findFragmentByTag(EKYC_TAG) == null)
            new EkycDialogFragment().showNow(manager, EKYC_TAG);
    }

    private void verifyFace(byte[] jpeg) {
        if (!active() || draft.step != Step.FACE || busy()) return;
        draft.autoScanPending = false;
        draft.faceMatch = api.verifyLoanFace(draft.requestId, jpeg);
        render();
        watchFace();
    }

    private void watchFace() {
        Task<BackendApiClient.Response> task = draft.faceMatch;
        if (task == null || task == watchedFace) return;
        watchedFace = task;
        task.addOnCompleteListener(result -> {
            if (!active() || draft.faceMatch != result) return;
            draft.faceMatch = null;
            try {
                if (!response(result).getBoolean("verified")) throw new IOException("FACE_MISMATCH");
                draft.matched = true;
                moveTo(draft.afterFace, "");
            } catch (Exception error) {
                if (redirectIfPending(error)) return;
                String code = error.getMessage();
                draft.needsEkyc = "LOAN_EKYC_REQUIRED".equals(code);
                draft.message = faceError(code == null ? "" : code);
                render();
            }
        });
    }

    private String faceError(String code) {
        switch (code) {
            case "FACE_MISMATCH":
                return "Khuôn mặt chưa khớp. Hãy nhìn thẳng và thử lại ở nơi đủ sáng.";
            case "LOAN_EKYC_REQUIRED":
                return eligibilityMessage("");
            case "FACE_NOT_ENROLLED":
            case "FACE_TEMPLATE_OUTDATED":
                return "Mẫu khuôn mặt cần cập nhật. Vào Hồ sơ để đăng ký lại eKYC.";
            case "FACE_SETUP_REQUIRED":
                return "Dịch vụ xác thực khuôn mặt hiện chưa sẵn sàng.";
            case "FACE_BUSY":
            case "RATE_LIMITED":
                return "Không thể quét lúc này. Vui lòng chờ và thử lại.";
            default:
                return "Không xác thực được khuôn mặt. Vui lòng quét lại.";
        }
    }

    private void submit(long amount) {
        if (busy()) return;
        JSONObject loan;
        try {
            loan = new JSONObject()
                    .put("amountMinor", amount)
                    .put("termMonths", TERMS[draft.term])
                    .put("paymentFrequency", FREQUENCIES[draft.frequency])
                    .put("purpose", draft.purpose.trim())
                    .put("requestId", draft.requestId)
                    .put("collateral", draft.description.trim());
        } catch (JSONException error) {
            setMessage("Không chuẩn bị được hồ sơ. Vui lòng thử lại.");
            return;
        }
        JSONArray ids = new JSONArray();
        Task<JSONArray> uploads = Tasks.forResult(ids);
        for (Photo photo : draft.photos) {
            uploads = uploads.onSuccessTask(ignored -> upload(draft.requestId, photo)
                    .onSuccessTask(id -> Tasks.forResult(ids.put(id))));
        }
        draft.submission = uploads.onSuccessTask(result ->
                api.post("/loans/applications", loan.put("photoIds", result).toString()));
        setMessage("");
        hideKeyboard();
        updateWaiting();
        watchSubmission();
    }

    private void watchSubmission() {
        Task<BackendApiClient.Response> task = draft.submission;
        if (task == null || task == watchedSubmission) return;
        watchedSubmission = task;
        task.addOnCompleteListener(result -> {
            if (!active() || draft.submission != result) return;
            draft.submission = null;
            try {
                response(result);
                moveTo(Step.DONE, "");
                getParentFragmentManager().setFragmentResult(SUBMITTED, Bundle.EMPTY);
            } catch (Exception error) {
                if (redirectIfPending(error)) return;
                String code = error.getMessage();
                if ("LOAN_FACE_REQUIRED".equals(code) || "LOAN_EKYC_REQUIRED".equals(code)) {
                    draft.matched = false;
                    draft.afterFace = Step.REVIEW;
                    draft.needsEkyc = "LOAN_EKYC_REQUIRED".equals(code);
                    moveTo(Step.FACE, draft.needsEkyc ? "Vui lòng kiểm tra lại trạng thái eKYC." :
                            "Phiên xác thực đã hết hiệu lực. Hãy quét lại để tiếp tục.");
                    return;
                }
                if ("INVALID_LOAN_PHOTO".equals(code)) {
                    for (Photo photo : draft.photos) photo.uploadId = null;
                }
                if ("LOAN_STORAGE_UNAVAILABLE".equals(code)) {
                    draft.message = "Dịch vụ lưu ảnh chưa sẵn sàng. Vui lòng thử lại.";
                } else if ("ACTIVE_CHECKING_REQUIRED".equals(code)) {
                    draft.message = "Bạn cần tài khoản thanh toán đang hoạt động để đăng ký vay.";
                } else {
                    draft.message = "Không gửi được hồ sơ. Bạn có thể thử lại với các ảnh đã chọn.";
                }
                setMessage(draft.message);
                updateWaiting();
                revealStatus();
            }
        });
    }

    private boolean redirectIfPending(Exception error) {
        if (!"LOAN_PENDING_EXISTS".equals(error.getMessage())) return false;
        dismissAllowingStateLoss();
        getParentFragmentManager().setFragmentResult(PENDING_EXISTS, Bundle.EMPTY);
        return true;
    }

    private Task<String> upload(String requestId, Photo photo) throws JSONException {
        if (photo.uploadId != null) return Tasks.forResult(photo.uploadId);
        JSONObject body = new JSONObject().put("requestId", requestId)
                .put("mime", "image/jpeg").put("bytes", photo.jpeg.length);
        return api.post("/loans/collateral/uploads", body.toString()).onSuccessTask(result -> {
            JSONObject ticket = response(Tasks.forResult(result));
            JSONObject target = ticket.getJSONObject("upload");
            return api.uploadToPresignedPost(target.getString("url"), target.getJSONObject("fields"),
                    "image/jpeg", photo.jpeg).onSuccessTask(uploaded -> {
                if (uploaded.statusCode < 200 || uploaded.statusCode >= 300) throw new IOException("LOAN_UPLOAD_FAILED");
                photo.uploadId = ticket.getString("id");
                return Tasks.forResult(photo.uploadId);
            });
        });
    }

    private static JSONObject response(Task<BackendApiClient.Response> task) throws Exception {
        if (!task.isSuccessful() || task.getResult() == null) {
            Exception error = task.getException();
            if (error != null) throw error;
            throw new IOException("LOAN_REQUEST_FAILED");
        }
        BackendApiClient.Response result = task.getResult();
        JSONObject body = new JSONObject(result.body);
        if (result.statusCode < 200 || result.statusCode >= 300)
            throw new IOException(body.optString("error", "LOAN_REQUEST_FAILED"));
        return body;
    }

    private void loadRate() {
        if (draft.rateBps >= 0 || loadingRate) return;
        loadingRate = true;
        api.get("/products/rates").addOnCompleteListener(task -> {
            loadingRate = false;
            try {
                draft.rateBps = response(task).getInt("loanRateBasisPoints");
            } catch (Exception ignored) {
                return;
            }
            if (active() && draft.step == Step.REVIEW) updateEstimate();
        });
    }

    private long amountValue() {
        try {
            return Long.parseLong(draft.amount.trim());
        } catch (NumberFormatException error) {
            return 0;
        }
    }

    private void updateEstimate() {
        if (estimate == null) return;
        estimate.setVisibility(draft.rateBps < 0 ? View.GONE : View.VISIBLE);
        if (draft.rateBps < 0) return;
        long amount = amountValue();
        int months = TERMS[draft.term];
        boolean biweekly = draft.frequency == 1;
        int periods = biweekly ? Math.max(1, Math.round(months * 26f / 12f)) : months;
        double rate = draft.rateBps / 10_000.0 / (biweekly ? 26.0 : 12.0);
        double factor = Math.pow(1 + rate, periods);
        long payment = Math.round(rate == 0 ? (double) amount / periods : amount * rate * factor / (factor - 1));
        String annual = String.format(Locale.forLanguageTag("vi-VN"), "Lãi suất %.2f%%/năm", draft.rateBps / 100.0);
        estimate.setText(amount == 0 ? annual : annual + "\nTrả góp dự kiến: " +
                ReadSummaryFormatter.formatCurrency(payment, "VND") + (biweekly ? " / 2 tuần" : " / tháng"));
    }

    private void goBack() {
        if (waiting()) return;
        switch (draft.step) {
            case ASSET:
                draft.afterFace = Step.ASSET;
                moveTo(Step.FACE, "");
                break;
            case REVIEW:
                moveTo(Step.ASSET, "");
                break;
            default:
                dismiss();
        }
    }

    private void moveTo(Step step, String message) {
        hideKeyboard();
        draft.step = step;
        draft.message = message;
        render();
        scroll.scrollTo(0, 0);
        content.setFocusableInTouchMode(true);
        content.requestFocus();
        if (step == Step.REVIEW) loadRate();
    }

    private boolean busy() {
        return draft.faceMatch != null || draft.photoImport != null || draft.submission != null;
    }

    private boolean waiting() {
        return busy() || (draft.step == Step.FACE && draft.autoScanPending);
    }

    private void updateWaiting() {
        boolean waiting = waiting();
        setCancelable(!waiting);
        back.setEnabled(!waiting);
        screen.setImportantForAccessibility(waiting ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        if (!waiting) {
            loadingOverlay.hide();
            return;
        }
        String label = draft.submission != null ? "Đang gửi hồ sơ vay"
                : draft.photoImport != null ? "Đang đọc ảnh tài sản"
                : draft.faceMatch != null ? "Đang xác thực khuôn mặt" : "Đang kiểm tra eKYC";
        processing.setContentDescription(label);
        loadingOverlay.show();
        processing.requestFocus();
    }

    private boolean active() {
        return isAdded() && content != null && getDialog() != null;
    }

    private void hideKeyboard() {
        if (getView() == null) return;
        InputMethodManager ime = requireContext().getSystemService(InputMethodManager.class);
        if (ime != null) ime.hideSoftInputFromWindow(getView().getWindowToken(), 0);
    }

    private boolean keyboardVisible() {
        return getView() != null && FullscreenInsets.isKeyboardVisible(ViewCompat.getRootWindowInsets(getView()));
    }

    private void setMessage(String message) {
        if (!isAdded()) return;
        draft.message = message;
        if (status != null) {
            status.setText(message);
            status.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    private void revealStatus() {
        TextView message = status;
        if (message == null || message.getVisibility() != View.VISIBLE) return;
        message.post(() -> message.requestRectangleOnScreen(new android.graphics.Rect(
                0, 0, message.getWidth(), message.getHeight()), false));
    }

    private void heading(String title) {
        TextView heading = text(title, 24, R.color.ink, true);
        ViewCompat.setAccessibilityHeading(heading, true);
        add(content, heading, 10);
    }

    private void addStatus() {
        status = text(draft.message, 14, R.color.ink, false);
        status.setVisibility(draft.message.isEmpty() ? View.GONE : View.VISIBLE);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(content, status, 10);
    }

    private TextInputEditText input(LinearLayout parent, String label, String placeholder, String value, int maxLength,
                                    int inputType, Consumer<String> changed) {
        TextInputLayout layout = new TextInputLayout(requireContext());
        layout.setHint(label);
        layout.setPlaceholderText(placeholder);
        TextInputEditText field = new TextInputEditText(layout.getContext());
        if ((inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0) {
            field.setSingleLine(true);
            field.setImeOptions(EditorInfo.IME_ACTION_DONE);
            field.setOnEditorActionListener((view, action, event) -> {
                if (action != EditorInfo.IME_ACTION_DONE) return false;
                hideKeyboard();
                return true;
            });
        }
        field.setInputType(inputType);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxLength)});
        field.setText(value);
        field.setOnFocusChangeListener((view, focused) -> {
            if (focused && keyboardVisible()) FullscreenInsets.revealFocusedView(screen);
        });
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                changed.accept(text.toString());
            }
            @Override public void afterTextChanged(android.text.Editable text) { }
        });
        layout.addView(field);
        add(parent, layout, 12);
        return field;
    }

    private void addSpinner(LinearLayout container, String label, String[] options,
                            int selected, IntConsumer changed) {
        TextView title = text(label, 14, R.color.ink, true);
        Spinner spinner = new Spinner(requireContext());
        spinner.setId(View.generateViewId());
        title.setLabelFor(spinner.getId());
        spinner.setMinimumHeight(dp(48));
        ArrayAdapter<String> adapter = new ArrayAdapter<>(requireContext(), R.layout.item_nimbus_spinner, options);
        adapter.setDropDownViewResource(R.layout.item_nimbus_dropdown);
        spinner.setAdapter(adapter);
        spinner.setSelection(selected);
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (spinner.isAttachedToWindow()) changed.accept(position);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
        add(container, title, 9);
        add(container, spinner, 2);
    }

    private LinearLayout photoStrip(LinearLayout parent) {
        HorizontalScrollView strip = new HorizontalScrollView(requireContext());
        LinearLayout row = new LinearLayout(requireContext());
        strip.addView(row);
        add(parent, strip, 10);
        return row;
    }

    private void updatePhotos() {
        photoCount.setText("Ảnh tài sản · " + draft.photos.size() + "/" + MAX_IMAGES);
        take.setEnabled(!busy() && draft.photos.size() < MAX_IMAGES);
        choose.setEnabled(!busy() && draft.photos.size() < MAX_IMAGES);
        ((View) photosRow.getParent()).setVisibility(draft.photos.isEmpty() ? View.GONE : View.VISIBLE);
        renderPhotos(photosRow, true);
    }

    private void renderPhotos(LinearLayout row, boolean editable) {
        row.removeAllViews();
        for (int i = 0; i < draft.photos.size(); i++) {
            Photo photo = draft.photos.get(i);
            int number = i + 1;
            LinearLayout tile = column();
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(104), -2);
            params.rightMargin = dp(8);
            row.addView(tile, params);
            ImageView preview = new ImageView(requireContext());
            preview.setImageBitmap(photo.thumbnail);
            preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
            preview.setContentDescription("Ảnh tài sản " + number);
            tile.addView(preview, new LinearLayout.LayoutParams(-1, dp(76)));
            if (editable) {
                MaterialButton remove = action(tile, "Xóa", false, () -> {
                    draft.photos.remove(photo);
                    setMessage("");
                    updatePhotos();
                    take.requestFocus();
                });
                remove.setContentDescription("Xóa ảnh tài sản " + number);
                remove.setEnabled(!busy());
            }
        }
    }

    private void importPhotos(List<Uri> uris) {
        int remaining = MAX_IMAGES - draft.photos.size();
        if (draft.step != Step.ASSET || busy() || uris.isEmpty() || remaining <= 0) {
            deleteCapture();
            return;
        }
        draft.photoImport = picker.process(uris, remaining);
        if (active()) {
            hideKeyboard();
            setMessage("");
            updateWaiting();
        }
        watchPhotoImport();
    }

    private void watchPhotoImport() {
        Task<FaceGalleryPicker.Images> task = draft.photoImport;
        if (task == null || task == watchedPhotoImport) return;
        watchedPhotoImport = task;
        task.addOnCompleteListener(result -> {
            if (!active() || draft.photoImport != result) return;
            draft.photoImport = null;
            deleteCapture();
            draft.message = "";
            if (result.isSuccessful()) {
                FaceGalleryPicker.Images images = result.getResult();
                for (byte[] jpeg : images.photos) draft.photos.add(new Photo(jpeg));
                if (images.unreadable > 0) {
                    draft.message = "Không đọc được " + images.unreadable + " ảnh. Vui lòng chọn ảnh khác.";
                }
                if (images.exceededLimit) {
                    if (!draft.message.isEmpty()) draft.message += "\n";
                    draft.message += "Chỉ thêm ảnh trong giới hạn 5 ảnh mỗi hồ sơ.";
                }
            } else {
                draft.message = "Không đọc được ảnh. Vui lòng thử lại.";
            }
            updatePhotos();
            setMessage(draft.message);
            updateWaiting();
            revealStatus();
        });
    }

    private MaterialButton photoAction(LinearLayout row, String label, Runnable action) {
        MaterialButton button = button(label, false, action);
        button.setPaddingRelative(dp(10), button.getPaddingTop(), dp(10), button.getPaddingBottom());
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -2, 1f);
        if (row.getChildCount() > 0) size.leftMargin = dp(8);
        row.addView(button, size);
        return button;
    }

    private MaterialButton action(LinearLayout parent, String label, boolean primary, Runnable action) {
        MaterialButton button = button(label, primary, action);
        add(parent, button, 8);
        return button;
    }

    private MaterialButton button(String label, boolean primary, Runnable action) {
        int style = primary ? com.google.android.material.R.attr.materialButtonStyle :
                com.google.android.material.R.attr.materialButtonOutlinedStyle;
        MaterialButton button = new MaterialButton(requireContext(), null, style);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(14);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setMinHeight(dp(primary ? 54 : 48));
        button.setInsetTop(0);
        button.setInsetBottom(0);
        button.setCornerRadius(dp(primary ? 16 : 12));
        ColorStateList fill = new ColorStateList(
                new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{color(R.color.disabled_button), color(primary ? R.color.navy : R.color.glass_circle_btn)});
        button.setBackgroundTintList(fill);
        button.setTextColor(color(primary ? R.color.white : R.color.navy));
        if (!primary) {
            button.setStrokeColor(ColorStateList.valueOf(color(R.color.glass_border)));
            button.setStrokeWidth(dp(1));
        }
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView text = new TextView(requireContext());
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color(color));
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return text;
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(requireContext());
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout panel(LinearLayout parent, int top) {
        LinearLayout panel = column();
        panel.setBackgroundResource(R.drawable.glass_panel_soft);
        panel.setPadding(dp(14), dp(14), dp(14), dp(14));
        add(parent, panel, top);
        return panel;
    }

    private void add(LinearLayout parent, View view, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        parent.addView(view, params);
    }

    private void takePhoto() {
        if (busy() || draft.photos.size() >= MAX_IMAGES) return;
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            cameraPermission.launch(Manifest.permission.CAMERA);
            return;
        }
        try {
            File directory = new File(requireContext().getCacheDir(), "ekyc-camera");
            Files.createDirectories(directory.toPath());
            capture = File.createTempFile("collateral-", ".jpg", directory);
            camera.launch(captureUri());
        } catch (Exception error) {
            deleteCapture();
            setMessage("Không mở được máy ảnh. Bạn có thể tải ảnh từ thư viện.");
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

    private int color(int id) {
        return ContextCompat.getColor(requireContext(), id);
    }

    private int dp(int size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }
}
