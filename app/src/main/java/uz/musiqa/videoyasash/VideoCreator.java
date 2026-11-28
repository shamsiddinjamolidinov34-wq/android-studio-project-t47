package uz.musiqa.videoyasash;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.view.Surface;

import java.io.File;
import java.nio.ByteBuffer;

public class VideoCreator {

    public interface ProgressCallback {
        void onProgress(int percent, String message);
        void onSuccess(File outputFile);
        void onError(String errorMessage);
    }

    private static final int VIDEO_WIDTH = 1280;
    private static final int VIDEO_HEIGHT = 720;
    private static final int FRAME_RATE = 10; // Statik rasm uchun 10 FPS juda tez va yengil ishlaydi
    private static final int BIT_RATE = 2_000_000;

    public static void createMp4FromImageAndAudio(
            Context context,
            Bitmap sourceBitmap,
            Uri audioUri,
            File outputFile,
            ProgressCallback callback
    ) {
        MediaCodec videoEncoder = null;
        MediaExtractor audioExtractor = null;
        MediaMuxer muxer = null;

        try {
            callback.onProgress(5, "Audio fayl tekshirilmoqda...");

            // 1. Audio oqimini ochish (M4A/AAC yoki MP3)
            audioExtractor = new MediaExtractor();
            audioExtractor.setDataSource(context, audioUri, null);

            int audioTrackIndex = -1;
            MediaFormat audioFormat = null;
            for (int i = 0; i < audioExtractor.getTrackCount(); i++) {
                MediaFormat format = audioExtractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    audioTrackIndex = i;
                    audioFormat = format;
                    break;
                }
            }

            if (audioTrackIndex < 0 || audioFormat == null) {
                callback.onError("Tanlangan faylda audio oqimi topilmadi.");
                return;
            }

            audioExtractor.selectTrack(audioTrackIndex);
            long durationUs = audioFormat.containsKey(MediaFormat.KEY_DURATION)
                    ? audioFormat.getLong(MediaFormat.KEY_DURATION)
                    : 15_000_000L; // Agar davomiylik ko'rsatilmagan bo'lsa 15 soniya

            // Maksimal 5 daqiqalik cheklov (xotira to'lib qolmasligi uchun)
            if (durationUs > 300_000_000L) {
                durationUs = 300_000_000L;
            }

            // 2. Rasmni 1280x720 o'lchamga moslab tayyorlash (qora fonda markazlashtirilgan)
            Bitmap framedBitmap = prepareFramedBitmap(sourceBitmap, VIDEO_WIDTH, VIDEO_HEIGHT);

            // 3. H.264 (AVC) Video Encoder sozlash
            MediaFormat videoFormat = MediaFormat.createVideoFormat(
                    MediaFormat.MIMETYPE_VIDEO_AVC, VIDEO_WIDTH, VIDEO_HEIGHT
            );
            videoFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            videoFormat.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE);
            videoFormat.setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE);
            videoFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);

            videoEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            videoEncoder.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            Surface inputSurface = videoEncoder.createInputSurface();
            videoEncoder.start();

            if (outputFile.exists()) {
                outputFile.delete();
            }
            muxer = new MediaMuxer(outputFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

            int muxerVideoTrack = -1;
            int muxerAudioTrack = -1;
            boolean muxerStarted = false;

            // Agar audio AAC/M4A bo'lsa, to'g'ridan-to'g'ri muxer ga ulaymiz
            String audioMime = audioFormat.getString(MediaFormat.KEY_MIME);
            boolean canDirectMuxAudio = MediaFormat.MIMETYPE_AUDIO_AAC.equals(audioMime);

            if (canDirectMuxAudio) {
                muxerAudioTrack = muxer.addTrack(audioFormat);
            }

            MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
            long totalFrames = (durationUs * FRAME_RATE) / 1_000_000L;
            if (totalFrames < 10) totalFrames = 10;

            int lastReportedPercent = 10;
            callback.onProgress(10, "Video kadrlar yozilmoqda...");

            for (long frameIndex = 0; frameIndex <= totalFrames; frameIndex++) {
                // Kadrni Surface ga chizish
                Canvas canvas = inputSurface.lockCanvas(null);
                canvas.drawBitmap(framedBitmap, 0, 0, null);
                inputSurface.unlockCanvasAndPost(canvas);

                if (frameIndex == totalFrames) {
                    videoEncoder.signalEndOfInputStream();
                }

                // Encoder dan chiqqan ma'lumotlarni olish
                while (true) {
                    int encoderStatus = videoEncoder.dequeueOutputBuffer(bufferInfo, 10000);
                    if (encoderStatus == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        if (frameIndex < totalFrames) break;
                    } else if (encoderStatus == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat newFormat = videoEncoder.getOutputFormat();
                        muxerVideoTrack = muxer.addTrack(newFormat);
                        muxer.start();
                        muxerStarted = true;
                    } else if (encoderStatus >= 0) {
                        ByteBuffer encodedData = videoEncoder.getOutputBuffer(encoderStatus);
                        if (encodedData != null && (bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            if (bufferInfo.size > 0 && muxerStarted) {
                                encodedData.position(bufferInfo.offset);
                                encodedData.limit(bufferInfo.offset + bufferInfo.size);
                                bufferInfo.presentationTimeUs = (frameIndex * 1_000_000L) / FRAME_RATE;
                                muxer.writeSampleData(muxerVideoTrack, encodedData, bufferInfo);
                            }
                        }
                        videoEncoder.releaseOutputBuffer(encoderStatus, false);
                        if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            break;
                        }
                    }
                }

                int percent = 10 + (int) ((frameIndex * 70L) / totalFrames);
                if (percent - lastReportedPercent >= 10) {
                    lastReportedPercent = percent;
                    callback.onProgress(percent, "Video tayyorlanmoqda: " + percent + "%");
                }
            }

            // 4. Audio oqimini yozish (agar AAC/M4A bo'lsa)
            if (muxerStarted && canDirectMuxAudio && muxerAudioTrack >= 0) {
                callback.onProgress(85, "Musiqa videoga biriktirilmoqda...");
                ByteBuffer audioBuffer = ByteBuffer.allocate(256 * 1024);
                MediaCodec.BufferInfo audioInfo = new MediaCodec.BufferInfo();
                audioExtractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC);

                while (true) {
                    int sampleSize = audioExtractor.readSampleData(audioBuffer, 0);
                    if (sampleSize < 0) break;
                    long sampleTime = audioExtractor.getSampleTime();
                    if (sampleTime > durationUs) break;

                    audioInfo.offset = 0;
                    audioInfo.size = sampleSize;
                    audioInfo.presentationTimeUs = sampleTime;
                    audioInfo.flags = audioExtractor.getSampleFlags();
                    muxer.writeSampleData(muxerAudioTrack, audioBuffer, audioInfo);
                    audioExtractor.advance();
                }
            }

            callback.onProgress(100, "Video muvaffaqiyatli tayyorlandi!");
            if (muxerStarted) {
                muxer.stop();
            }
            muxer.release();
            muxer = null;

            videoEncoder.stop();
            videoEncoder.release();
            videoEncoder = null;

            audioExtractor.release();
            audioExtractor = null;

            callback.onSuccess(outputFile);

        } catch (Exception e) {
            callback.onError("Xatolik yuz berdi: " + e.getMessage());
        } finally {
            try { if (videoEncoder != null) videoEncoder.release(); } catch (Exception ignored) {}
            try { if (audioExtractor != null) audioExtractor.release(); } catch (Exception ignored) {}
            try { if (muxer != null) muxer.release(); } catch (Exception ignored) {}
        }
    }

    private static Bitmap prepareFramedBitmap(Bitmap src, int targetW, int targetH) {
        Bitmap output = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(output);
        canvas.drawColor(Color.BLACK);

        float scale = Math.min((float) targetW / src.getWidth(), (float) targetH / src.getHeight());
        int newW = Math.round(src.getWidth() * scale);
        int newH = Math.round(src.getHeight() * scale);
        int left = (targetW - newW) / 2;
        int top = (targetH - newH) / 2;

        Bitmap scaled = Bitmap.createScaledBitmap(src, newW, newH, true);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        canvas.drawBitmap(scaled, left, top, paint);
        return output;
    }
}
