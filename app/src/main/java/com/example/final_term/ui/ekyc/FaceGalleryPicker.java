package com.example.final_term.ui.ekyc;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.fragment.app.Fragment;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Selects photos and converts them to bounded, correctly oriented JPEGs. */
public final class FaceGalleryPicker {
    private static final ExecutorService IMAGE_WORK = Executors.newSingleThreadExecutor();
    private static final int MAX_DIMENSION = 1600;
    private static final int MAX_JPEG_BYTES = 5_000_000;

    private final Fragment fragment;
    private final ActivityResultLauncher<PickVisualMediaRequest> single;
    private final ActivityResultLauncher<PickVisualMediaRequest> multiple;

    public FaceGalleryPicker(Fragment fragment, int maxImages, Consumer<List<Uri>> selected) {
        this.fragment = fragment;
        single = fragment.registerForActivityResult(new ActivityResultContracts.PickVisualMedia(),
                uri -> selected.accept(uri == null ? List.of() : List.of(uri)));
        multiple = fragment.registerForActivityResult(
                new ActivityResultContracts.PickMultipleVisualMedia(maxImages), selected::accept);
    }

    public void open(int remaining) {
        if (remaining <= 0) return;
        PickVisualMediaRequest.Builder request = new PickVisualMediaRequest.Builder()
                .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE);
        if (remaining == 1) single.launch(request.build());
        else multiple.launch(request.setMaxItems(remaining).build());
    }

    public Task<Images> process(List<Uri> uris, int remaining) {
        ContentResolver resolver = fragment.requireContext().getContentResolver();
        return Tasks.call(IMAGE_WORK, () -> {
            List<byte[]> photos = new ArrayList<>();
            int unreadable = 0;
            int selected = Math.min(remaining, uris.size());
            for (Uri uri : uris.subList(0, selected)) {
                try {
                    photos.add(encode(resolver, uri));
                } catch (IOException | RuntimeException error) {
                    unreadable++;
                }
            }
            return new Images(photos, unreadable, selected < uris.size());
        });
    }

    public static final class Images {
        public final List<byte[]> photos;
        public final int unreadable;
        public final boolean exceededLimit;

        private Images(List<byte[]> photos, int unreadable, boolean exceededLimit) {
            this.photos = photos;
            this.unreadable = unreadable;
            this.exceededLimit = exceededLimit;
        }
    }

    private byte[] encode(android.content.ContentResolver resolver, Uri uri) throws IOException {
        Bitmap bitmap = decode(resolver, uri);
        try {
            try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 88, output)
                        || output.size() == 0 || output.size() > MAX_JPEG_BYTES) {
                    throw new IOException("Image cannot be encoded as a bounded JPEG");
                }
                return output.toByteArray();
            }
        } finally {
            bitmap.recycle();
        }
    }

    private Bitmap decode(android.content.ContentResolver resolver, Uri uri) throws IOException {
        if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.Source source = ImageDecoder.createSource(resolver, uri);
            return ImageDecoder.decodeBitmap(source, (decoder, info, sourceInfo) -> {
                int width = info.getSize().getWidth();
                int height = info.getSize().getHeight();
                double scale = Math.min(1, (double) MAX_DIMENSION / Math.max(width, height));
                decoder.setTargetSize(Math.max(1, (int) (width * scale)), Math.max(1, (int) (height * scale)));
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
        }

        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream input = resolver.openInputStream(uri)) {
            if (input == null) throw new IOException("Image is unavailable");
            BitmapFactory.decodeStream(input, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IOException("Invalid image");

        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / options.inSampleSize > MAX_DIMENSION * 2) {
            options.inSampleSize *= 2;
        }
        Bitmap original;
        try (InputStream input = resolver.openInputStream(uri)) {
            if (input == null) throw new IOException("Image is unavailable");
            original = BitmapFactory.decodeStream(input, null, options);
        }
        if (original == null) throw new IOException("Invalid image");

        int orientation;
        try (InputStream input = resolver.openInputStream(uri)) {
            if (input == null) throw new IOException("Image is unavailable");
            orientation = new ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        }
        Matrix matrix = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_ROTATE_90: matrix.setRotate(90); break;
            case ExifInterface.ORIENTATION_ROTATE_180: matrix.setRotate(180); break;
            case ExifInterface.ORIENTATION_ROTATE_270: matrix.setRotate(270); break;
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: matrix.setScale(-1, 1); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: matrix.setScale(1, -1); break;
            case ExifInterface.ORIENTATION_TRANSPOSE: matrix.setScale(-1, 1); matrix.postRotate(270); break;
            case ExifInterface.ORIENTATION_TRANSVERSE: matrix.setScale(-1, 1); matrix.postRotate(90); break;
            default: return scaleDown(original);
        }
        Bitmap oriented = Bitmap.createBitmap(original, 0, 0,
                original.getWidth(), original.getHeight(), matrix, true);
        if (oriented != original) original.recycle();
        return scaleDown(oriented);
    }

    private Bitmap scaleDown(Bitmap bitmap) {
        int largest = Math.max(bitmap.getWidth(), bitmap.getHeight());
        if (largest <= MAX_DIMENSION) return bitmap;
        float scale = (float) MAX_DIMENSION / largest;
        Bitmap resized = Bitmap.createScaledBitmap(bitmap,
                Math.max(1, Math.round(bitmap.getWidth() * scale)),
                Math.max(1, Math.round(bitmap.getHeight() * scale)), true);
        if (resized != bitmap) bitmap.recycle();
        return resized;
    }
}
