package top.saymzx.easycontrol.app.client.decode;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;

import java.util.ArrayList;
import java.util.Objects;

public class DecodecTools {
  private static ArrayList<String> hevcDecodecList = null;
  private static ArrayList<String> avcDecodecList = null;
  private static ArrayList<String> opusDecodecList = null;
  private static Boolean isSupportOpus = null;
  private static Boolean isSupportH265 = null;

  // 获取解码器列表
  private static void getDecodecList() {
    MediaCodecList mediaCodecList = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
    hevcDecodecList = new ArrayList<>();
    avcDecodecList = new ArrayList<>();
    opusDecodecList = new ArrayList<>();
    for (MediaCodecInfo mediaCodecInfo : mediaCodecList.getCodecInfos()) {
      if (!mediaCodecInfo.isEncoder()) {
        String codecName = mediaCodecInfo.getName();
        for (String supportType : mediaCodecInfo.getSupportedTypes()) {
          if (Objects.equals(supportType, MediaFormat.MIMETYPE_AUDIO_OPUS)) opusDecodecList.add(codecName);
          else {
            // 视频解码器要求硬件实现
            if (!codecName.startsWith("OMX.google") && !codecName.startsWith("c2.android")) {
              if (Objects.equals(supportType, MediaFormat.MIMETYPE_VIDEO_HEVC)) hevcDecodecList.add(codecName);
              else if (Objects.equals(supportType, MediaFormat.MIMETYPE_VIDEO_AVC)) avcDecodecList.add(codecName);
            }
          }
        }
      }
    }
  }

  // 获取解码器是否支持
  public static boolean isSupportOpus() {
    if (isSupportOpus != null) return isSupportOpus;
    if (opusDecodecList == null) getDecodecList();
    isSupportOpus = opusDecodecList.size() > 0;
    return isSupportOpus;
  }

  public static boolean isSupportH265() {
    if (isSupportH265 != null) return isSupportH265;
    if (hevcDecodecList == null) getDecodecList();
    isSupportH265 = hevcDecodecList.size() > 0;
    return isSupportH265;
  }

  // 获取视频最优解码器
  public static String getVideoDecoder(boolean h265) {
    if (hevcDecodecList == null || avcDecodecList == null) getDecodecList();
    ArrayList<String> allHardNormalDecodec = h265 ? hevcDecodecList : avcDecodecList;
    ArrayList<String> allHardLowLatencyDecodec = new ArrayList<>();
    for (String codecName : allHardNormalDecodec) if (codecName.contains("low_latency")) allHardLowLatencyDecodec.add(codecName);
    // 存在低延迟解码器
    if (allHardLowLatencyDecodec.size() > 0) return getC2Decodec(allHardLowLatencyDecodec);
    // 选择正常解码器
    if (allHardNormalDecodec.size() > 0) return getC2Decodec(allHardNormalDecodec);
    return "";
  }

  // 优选C2解码器
  private static String getC2Decodec(ArrayList<String> allHardDecodec) {
    for (String codecName : allHardDecodec) if (codecName.contains("c2")) return codecName;
    return allHardDecodec.get(0);
  }

  /**
   * 获取当前视频解码器能安全处理的最大边长。
   * 取宽/高能力上限的较小者并对齐到 64——因为 scrcpy 的 max_size 限制的是“长边”，
   * 只有把长边压到 min(宽上限,高上限)，短边才必然同时落在宽、高上限内。
   * 老设备（如骁龙410，能力 1920x1088）会得到 1088，避免镜像投屏 1080x2400 超出高上限而 OMX_ErrorHardware 黑屏。
   * 检测失败回退 1080（保守值）。
   */
  private static Integer cachedMaxAvc = null;
  private static Integer cachedMaxHevc = null;

  public static int getVideoDecoderMaxDimension(boolean h265) {
    Integer cached = h265 ? cachedMaxHevc : cachedMaxAvc;
    if (cached != null) return cached;
    int result = 1080;
    try {
      String codecName = getVideoDecoder(h265);
      if (codecName != null && !codecName.isEmpty()) {
        MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
        for (MediaCodecInfo info : list.getCodecInfos()) {
          if (!Objects.equals(info.getName(), codecName)) continue;
          String mime = h265 ? MediaFormat.MIMETYPE_VIDEO_HEVC : MediaFormat.MIMETYPE_VIDEO_AVC;
          MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(mime);
          if (caps == null) break;
          MediaCodecInfo.VideoCapabilities vc = caps.getVideoCapabilities();
          int maxW = vc.getSupportedWidths().getUpper();
          int maxH = vc.getSupportedHeights().getUpper();
          int min = Math.min(maxW, maxH);
          if (min >= 480) {
            // 向下对齐到 64，避免对齐问题
            result = (min / 64) * 64;
          }
          break;
        }
      }
    } catch (Throwable ignored) {
      result = 1080;
    }
    if (h265) cachedMaxHevc = result;
    else cachedMaxAvc = result;
    return result;
  }
}
