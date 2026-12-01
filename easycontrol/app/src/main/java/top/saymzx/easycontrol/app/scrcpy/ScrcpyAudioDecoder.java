package top.saymzx.easycontrol.app.scrcpy;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Handler;

import androidx.annotation.NonNull;

import java.nio.ByteBuffer;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * scrcpy 音频播放：
 * - raw 模式（audio_codec=raw）：收到的就是 48kHz/立体声/S16LE 裸 PCM，直接写 AudioTrack，
 *   绕过 AAC 编解码算法延迟（AAC-LC 通常 1024~2048 samples，约 21~43ms）。
 * - 编码模式（AAC/OPUS）：MediaCodec 解码后写 AudioTrack。
 */
public class ScrcpyAudioDecoder {
  private static final int SAMPLE_RATE = 48000;
  private static final int CHANNELS = 2;
  private final boolean raw;
  private final MediaCodec decodec;
  private final AudioTrack audioTrack;
  private final LinkedBlockingQueue<Integer> inputQueue = new LinkedBlockingQueue<>();
  private final MediaCodec.Callback callback = new MediaCodec.Callback() {
    @Override
    public void onInputBufferAvailable(@NonNull MediaCodec codec, int inIndex) {
      inputQueue.offer(inIndex);
    }

    @Override
    public void onOutputBufferAvailable(@NonNull MediaCodec codec, int outIndex, @NonNull MediaCodec.BufferInfo info) {
      try {
        ByteBuffer buffer = codec.getOutputBuffer(outIndex);
        if (buffer != null && info.size > 0) {
          audioTrack.write(buffer, info.size, AudioTrack.WRITE_BLOCKING);
        }
        codec.releaseOutputBuffer(outIndex, false);
      } catch (IllegalStateException ignored) {
      }
    }

    @Override
    public void onError(@NonNull MediaCodec codec, @NonNull MediaCodec.CodecException e) { }

    @Override
    public void onOutputFormatChanged(@NonNull MediaCodec codec, @NonNull MediaFormat format) { }
  };

  /**
   * @param csd0        编码模式下的解码器配置（AAC/OPUS 的 config 帧）；raw 模式传 null
   * @param codecId     ScrcpyProtocol.CODEC_RAW / CODEC_AAC / CODEC_OPUS
   * @param playHandler 编码模式下 MediaCodec 回调所在线程
   */
  public ScrcpyAudioDecoder(ByteBuffer csd0, Handler playHandler, int codecId) throws Exception {
    this.raw = (codecId == ScrcpyProtocol.CODEC_RAW);

    // 构建 AudioTrack（两种模式共用）
    int minBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
    // 低延迟缓冲：取 minBuf 与 10ms 的较大者。raw 每包 4096 字节（≈21.3ms），minBuf 通常已足够避免 underrun。
    int bufSize = Math.max(minBuf, 48000 * 2 * 2 * 10 / 1000);
    AudioAttributes attr = new AudioAttributes.Builder()
      .setUsage(AudioAttributes.USAGE_MEDIA)
      .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    AudioFormat af = new AudioFormat.Builder()
      .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
      .setSampleRate(SAMPLE_RATE)
      .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build();
    AudioTrack.Builder atBuilder = new AudioTrack.Builder()
      .setAudioAttributes(attr).setAudioFormat(af)
      .setTransferMode(AudioTrack.MODE_STREAM)
      .setBufferSizeInBytes(bufSize);
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
      atBuilder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
    audioTrack = atBuilder.build();
    audioTrack.play();

    if (raw) {
      // raw 模式：不需要解码器
      decodec = null;
      return;
    }

    // 编码模式：MediaCodec 解码
    String mime = (codecId == ScrcpyProtocol.CODEC_OPUS)
      ? MediaFormat.MIMETYPE_AUDIO_OPUS : MediaFormat.MIMETYPE_AUDIO_AAC;
    MediaCodec codec = MediaCodec.createDecoderByType(mime);
    MediaFormat format = MediaFormat.createAudioFormat(mime, SAMPLE_RATE, CHANNELS);
    if (csd0 != null) format.setByteBuffer("csd-0", csd0);
    if (codecId == ScrcpyProtocol.CODEC_OPUS) {
      ByteBuffer zero = ByteBuffer.wrap(new byte[]{0, 0, 0, 0, 0, 0, 0, 0});
      format.setByteBuffer("csd-1", zero);
      format.setByteBuffer("csd-2", zero);
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && playHandler != null)
      codec.setCallback(callback, playHandler);
    else codec.setCallback(callback);
    codec.configure(format, null, null, 0);
    codec.start();
    decodec = codec;
  }

  public boolean isRaw() {
    return raw;
  }

  public void decode(ByteBuffer data, long ptsUs) throws InterruptedException {
    if (raw) {
      // raw：直接把 PCM 写 AudioTrack（WRITE_BLOCKING 天然形成背压，不会无限积压）
      try {
        if (data.hasArray())
          audioTrack.write(data.array(), data.arrayOffset() + data.position(), data.remaining(), AudioTrack.WRITE_BLOCKING);
        else {
          ByteBuffer dup = data.duplicate();
          audioTrack.write(dup, dup.remaining(), AudioTrack.WRITE_BLOCKING);
        }
      } catch (Exception ignored) {
      }
      return;
    }
    try {
      int inIndex = inputQueue.take();
      ByteBuffer in = decodec.getInputBuffer(inIndex);
      if (in == null) return;
      int size = data.remaining();
      in.clear();
      in.put(data);
      decodec.queueInputBuffer(inIndex, 0, size, ptsUs, 0);
    } catch (IllegalStateException ignored) {
    }
  }

  public void release() {
    if (decodec != null) {
      try { decodec.stop(); decodec.release(); } catch (Exception ignored) { }
    }
    try { audioTrack.stop(); audioTrack.release(); } catch (Exception ignored) { }
  }
}
