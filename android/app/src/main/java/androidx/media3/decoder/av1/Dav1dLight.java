package androidx.media3.decoder.av1;

/**
 * 1.9.263: en equipos lentos se apagan los filtros caros de AV1 (CDEF y restauración). Lo fija App.onCreate.
 * 05-12: en una clase propia y chica. Antes vivía en Libgav1VideoRenderer: fijarlo al abrir la app cargaba y comprobaba
 * esa clase y toda la cadena de renderizadores de Media3 en el hilo de la pantalla (reportes de trabas: 0,3 s en un
 * celular, más en un TV box), aunque solo se fueran a ver canales.
 */
public final class Dav1dLight {
  private Dav1dLight() {}

  public static volatile boolean light = false;
}
