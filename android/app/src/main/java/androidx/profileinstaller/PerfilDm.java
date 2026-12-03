package androidx.profileinstaller;

import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 03-12: el perfil de arranque de una APK (assets/dexopt/baseline.prof + .profm) pasado al formato de ESTE equipo,
 * listo para ir como «primary.prof» en un .dm junto con la APK al instalarla (Android compila la app en el momento,
 * como cuando instala Play Store). Es lo mismo que hace DeviceProfileWriter al abrir la app, pero leyendo directo
 * del archivo de la APK (sin AssetManager): va en este paquete para usar el transcodificador de la librería.
 * null si el equipo no lo admite o la APK no trae perfil.
 */
public final class PerfilDm {
    private PerfilDm() {}

    static byte[] desired(int sdk) {
        // 1.9.340: librería 1.4.1, sin tope arriba (Android 12 en adelante, incluidos 15, 16…, usan el formato S)
        if (sdk < 24) return null;
        if (sdk <= 25) return ProfileVersion.V001_N;
        if (sdk == 26) return ProfileVersion.V005_O;
        if (sdk == 27) return ProfileVersion.V009_O_MR1;
        if (sdk <= 30) return ProfileVersion.V010_P;
        return ProfileVersion.V015_S;
    }

    static boolean needsMeta(int sdk) { return sdk <= 25 || sdk >= 31; }

    public static byte[] build(java.io.File apk, String apkName) throws Exception {
        return build(apk, apkName, Build.VERSION.SDK_INT);
    }

    public static byte[] build(java.io.File apk, String apkName, int sdk) throws Exception {
        byte[] want = desired(sdk);
        if (want == null) return null;
        try (ZipFile z = new ZipFile(apk)) {
            ZipEntry pe = z.getEntry("assets/dexopt/baseline.prof");
            if (pe == null) return null;
            DexProfileData[] profile;
            try (InputStream is = z.getInputStream(pe)) {
                byte[] version = ProfileTranscoder.readHeader(is, ProfileTranscoder.MAGIC_PROF);
                profile = ProfileTranscoder.readProfile(is, version, apkName);
            }
            if (needsMeta(sdk)) {
                ZipEntry me = z.getEntry("assets/dexopt/baseline.profm");
                if (me == null) return null;
                try (InputStream is = z.getInputStream(me)) {
                    byte[] metaVersion = ProfileTranscoder.readHeader(is, ProfileTranscoder.MAGIC_PROFM);
                    profile = ProfileTranscoder.readMeta(is, metaVersion, want, profile);
                }
            }
            if (profile == null) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ProfileTranscoder.writeHeader(out, want);
            if (!ProfileTranscoder.transcodeAndWriteBody(out, want, profile)) return null;
            return out.toByteArray();
        }
    }
}
