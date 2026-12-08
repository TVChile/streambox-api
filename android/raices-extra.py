#!/usr/bin/env python3
# Arma app/src/main/assets/raices_extra.pem (1.9.407): las raíces de confianza ACTUALES (la lista de Mozilla que publica
# curl.se) que le faltan a alguna versión de Android de las TV y celulares que usan la app (7.0 a 14). La app las usa
# SOLO si Android rechaza un certificado (ExtraTrust.kt). Volver a correrlo de vez en cuando (o si un reporte
# «certificado» de /v1/diag muestra una raíz nueva):  python3 android/raices-extra.py
# Necesita openssl. Pide 1 archivo a curl.se y 1 lista por versión a android.googlesource.com.
import json, os, re, subprocess, sys, tempfile, urllib.request, datetime

VERSIONES = ["refs/tags/android-7.0.0_r36", "refs/heads/nougat-mr1-release", "refs/heads/oreo-release",
             "refs/heads/pie-release", "refs/heads/android10-release", "refs/heads/android11-release",
             "refs/heads/android12-release", "refs/heads/android13-release", "refs/heads/android14-release"]
AQUI = os.path.dirname(os.path.abspath(__file__))
SALIDA = os.path.join(AQUI, "app/src/main/assets/raices_extra.pem")

def bajar(url):
    with urllib.request.urlopen(url, timeout=60) as r:
        return r.read().decode("utf-8")

def en_android(ref):
    t = bajar(f"https://android.googlesource.com/platform/system/ca-certificates/+/{ref}/files/?format=JSON")
    return {e["name"].split(".")[0] for e in json.loads(t[t.index("{"):])["entries"]}

def openssl(pem, *args):
    return subprocess.run(["openssl", "x509", "-noout", *args], input=pem, capture_output=True, text=True).stdout.strip()

moz = bajar("https://curl.se/ca/cacert.pem")
fecha = re.search(r"as of: (.+)", moz).group(1).strip()
pems = re.findall(r"-----BEGIN CERTIFICATE-----.+?-----END CERTIFICATE-----", moz, re.S)
tienen = {v: en_android(v) for v in VERSIONES}
faltan = []
for p in pems:
    h = openssl(p, "-subject_hash_old")
    sin = [v.split("/")[-1] for v in VERSIONES if h not in tienen[v]]
    if sin:
        faltan.append((openssl(p, "-subject", "-nameopt", "oneline").removeprefix("subject="), sin, p))
with open(SALIDA, "w") as f:
    f.write(f"# Raíces de confianza actuales (Mozilla, curl.se, {fecha}) que le faltan a alguna versión de Android 7–14.\n")
    f.write(f"# Las arma android/raices-extra.py ({datetime.date.today()}); la app las usa SOLO si Android rechaza un certificado.\n")
    for nombre, sin, p in faltan:
        f.write(f"\n# {nombre}\n# falta en: {', '.join(sin)}\n{p}\n")
print(f"{len(faltan)} raíces → {SALIDA}")
