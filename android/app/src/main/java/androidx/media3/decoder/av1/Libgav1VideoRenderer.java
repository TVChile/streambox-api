package androidx.media3.decoder.av1;

import android.os.Handler;
import androidx.annotation.Nullable;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.video.VideoRendererEventListener;

/**
 * 1.9.260 (pedido del usuario 21-11: «que sí o sí reproduzca Nuve+ de forma gratis»). Media3 1.8 busca por su nombre
 * esta clase (la del decodificador viejo, libgav1) para el AV1 por software cuando el equipo no tiene uno por hardware.
 * La usamos para entregarle dav1d (el decodificador de AV1 más rápido, de Media3 1.9): así DefaultRenderersFactory lo
 * agrega solo, detrás del decodificador del equipo (si la TV trae AV1 por hardware, se usa ese).
 */
@UnstableApi
public final class Libgav1VideoRenderer extends Libdav1dVideoRenderer {
  /**
   * 1.9.263 (el usuario: «ahora sí reproduce Nuve+ pero se pega a full», SDMC DECO ENTEL): en equipos lentos se apagan
   * los filtros caros de AV1 (CDEF y restauración). Lo fija App.onCreate.
   */
  public static volatile boolean light = false;

  public Libgav1VideoRenderer(
      long allowedJoiningTimeMs,
      @Nullable Handler eventHandler,
      @Nullable VideoRendererEventListener eventListener,
      int maxDroppedFramesToNotify) {
    // Hilos: los que decida dav1d (todos los núcleos); hasta 4 cuadros a la vez (antes 2) y 6 cuadros de holgura
    super(
        allowedJoiningTimeMs,
        eventHandler,
        eventListener,
        maxDroppedFramesToNotify,
        THREAD_COUNT_DECODER_DEFAULT,
        /* maxFrameDelay= */ 4,
        /* numInputBuffers= */ 8,
        /* numOutputBuffers= */ 6,
        /* useCustomAllocator= */ false);
  }
}
