package uz.musiqa.videoyasash;

import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;

public class MainActivity extends AppCompatActivity {

    private Button btnPickImage;
    private Button btnPickAudio;
    private Button btnCreateVideo;
    private Button btnShareVideo;

    private TextView tvImageStatus;
    private TextView tvAudioStatus;
    private TextView tvStatus;
    private ImageView ivPreview;
    private ProgressBar progressBar;

    private Uri selectedImageUri = null;
    private Uri selectedAudioUri = null;
    private File lastGeneratedVideo = null;

    private final ActivityResultLauncher<String[]> imagePickerLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    selectedImageUri = uri;
                    String name = getFileName(uri);
                    tvImageStatus.setText("Rasm tanlandi: " + name);
                    ivPreview.setImageURI(uri);
                    ivPreview.setContentDescription("Tanlangan rasm: " + name);
                    announceForScreenReader("Rasm tanlandi: " + name);
                }
            });

    private final ActivityResultLauncher<String[]> audioPickerLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    selectedAudioUri = uri;
                    String name = getFileName(uri);
                    tvAudioStatus.setText("Musiqa tanlandi: " + name);
                    announceForScreenReader("Musiqa tanlandi: " + name);
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        btnPickImage = findViewById(R.id.btnPickImage);
        btnPickAudio = findViewById(R.id.btnPickAudio);
        btnCreateVideo = findViewById(R.id.btnCreateVideo);
        btnShareVideo = findViewById(R.id.btnShareVideo);

        tvImageStatus = findViewById(R.id.tvImageStatus);
        tvAudioStatus = findViewById(R.id.tvAudioStatus);
        tvStatus = findViewById(R.id.tvStatus);
        ivPreview = findViewById(R.id.ivPreview);
        progressBar = findViewById(R.id.progressBar);

        btnPickImage.setOnClickListener(v ->
                imagePickerLauncher.launch(new String[]{"image/*"})
        );

        btnPickAudio.setOnClickListener(v ->
                audioPickerLauncher.launch(new String[]{"audio/mp4", "audio/aac", "audio/*"})
        );

        btnCreateVideo.setOnClickListener(v -> startVideoGeneration());

        btnShareVideo.setOnClickListener(v -> shareGeneratedVideo());
    }

    private void startVideoGeneration() {
        if (selectedImageUri == null) {
            String msg = "Iltimos, avval 1-tugma orqali rasm tanlang.";
            tvStatus.setText("Holat: " + msg);
            announceForScreenReader(msg);
            return;
        }
        if (selectedAudioUri == null) {
            String msg = "Iltimos, avval 2-tugma orqali musiqa tanlang.";
            tvStatus.setText("Holat: " + msg);
            announceForScreenReader(msg);
            return;
        }

        btnCreateVideo.setEnabled(false);
        btnShareVideo.setVisibility(View.GONE);
        progressBar.setVisibility(View.VISIBLE);
        progressBar.setProgress(0);
        tvStatus.setText("Holat: Video tayyorlanmoqda, biroz kuting...");
        announceForScreenReader("Video tayyorlash boshlandi. Biroz kuting.");

        new Thread(() -> {
            try {
                InputStream is = getContentResolver().openInputStream(selectedImageUri);
                Bitmap bitmap = BitmapFactory.decodeStream(is);
                if (is != null) is.close();

                if (bitmap == null) {
                    runOnUiThread(() -> {
                        btnCreateVideo.setEnabled(true);
                        progressBar.setVisibility(View.GONE);
                        tvStatus.setText("Xatolik: Rasmni o'qib bo'lmadi.");
                    });
                    return;
                }

                File outFile = new File(getCacheDir(), "Rasm_Musiqa_Video_" + System.currentTimeMillis() + ".mp4");

                VideoCreator.createMp4FromImageAndAudio(
                        this,
                        bitmap,
                        selectedAudioUri,
                        outFile,
                        new VideoCreator.ProgressCallback() {
                            @Override
                            public void onProgress(int percent, String message) {
                                runOnUiThread(() -> {
                                    progressBar.setProgress(percent);
                                    tvStatus.setText("Holat: " + message);
                                });
                            }

                            @Override
                            public void onSuccess(File outputFile) {
                                lastGeneratedVideo = outputFile;
                                saveToPublicMovies(outputFile);
                                runOnUiThread(() -> {
                                    btnCreateVideo.setEnabled(true);
                                    progressBar.setVisibility(View.GONE);
                                    btnShareVideo.setVisibility(View.VISIBLE);
                                    String doneMsg = "Tayyor! Video galereyadagi Movies papkasiga saqlandi.";
                                    tvStatus.setText("Holat: " + doneMsg);
                                    announceForScreenReader(doneMsg);
                                });
                            }

                            @Override
                            public void onError(String errorMessage) {
                                runOnUiThread(() -> {
                                    btnCreateVideo.setEnabled(true);
                                    progressBar.setVisibility(View.GONE);
                                    tvStatus.setText("Xatolik: " + errorMessage);
                                    announceForScreenReader("Xatolik yuz berdi: " + errorMessage);
                                });
                            }
                        }
                );
            } catch (Exception e) {
                runOnUiThread(() -> {
                    btnCreateVideo.setEnabled(true);
                    progressBar.setVisibility(View.GONE);
                    tvStatus.setText("Xatolik: " + e.getMessage());
                });
            }
        }).start();
    }

    private void saveToPublicMovies(File videoFile) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Video.Media.DISPLAY_NAME, videoFile.getName());
                values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
                values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/RasmMusiqaVideo");

                Uri uri = getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
                if (uri != null) {
                    try (OutputStream out = getContentResolver().openOutputStream(uri);
                         FileInputStream in = new FileInputStream(videoFile)) {
                        byte[] buf = new byte[8192];
                        int len;
                        while ((len = in.read(buf)) > 0) {
                            out.write(buf, 0, len);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void shareGeneratedVideo() {
        if (lastGeneratedVideo == null || !lastGeneratedVideo.exists()) return;
        Uri contentUri = FileProvider.getUriForFile(
                this,
                getPackageName() + ".fileprovider",
                lastGeneratedVideo
        );
        Intent shareIntent = new Intent(Intent.ACTION_SEND);
        shareIntent.setType("video/mp4");
        shareIntent.putExtra(Intent.EXTRA_STREAM, contentUri);
        shareIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(shareIntent, "Videoni ulashish"));
    }

    private String getFileName(Uri uri) {
        String result = "fayl";
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    result = cursor.getString(idx);
                }
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    private void announceForScreenReader(String text) {
        tvStatus.announceForAccessibility(text);
    }
}
