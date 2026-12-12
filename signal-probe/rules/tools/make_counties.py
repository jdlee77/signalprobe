"""Makes CountyShapes.kt: the counties of Oregon, Washington and Idaho, and of California and Nevada near Oregon.

Source: US Census Bureau cartographic boundary file cb_2023_us_county_500k (public domain),
https://www2.census.gov/geo/tiger/GENZ2023/shp/cb_2023_us_county_500k.zip

Needs GDAL (ogr2ogr). Run from this folder:
  python3 make_counties.py <path to cb_2023_us_county_500k.shp>
"""
import json, os, subprocess, sys, tempfile

shp = sys.argv[1]
layer = os.path.splitext(os.path.basename(shp))[0]
out = os.path.join(tempfile.mkdtemp(), "near.geojson")
# Oregon, Washington and Idaho, plus CA/NV counties within about 30 km of Oregon; simplified to about 100 m.
sql = (f"SELECT NAME, STUSPS, geometry FROM {layer} WHERE STATEFP IN ('41','53','16') OR (STATEFP IN ('06','32') "
       f"AND ST_Intersects(geometry, (SELECT ST_Buffer(ST_Union(geometry), 0.3) FROM {layer} WHERE STATEFP='41')))")
subprocess.run(["ogr2ogr", "-f", "GeoJSON", "-dialect", "sqlite", "-sql", sql, "-simplify", "0.001", out, shp], check=True)

def enc(v):
    v = ~(v << 1) if v < 0 else v << 1
    s = ""
    while v >= 0x20:
        s += chr((0x20 | (v & 0x1f)) + 63); v >>= 5
    return s + chr(v + 63)

def ring(r):
    px = py = 0; s = ""
    for x, y in r:
        X = round(x * 1e4); Y = round(y * 1e4)
        s += enc(Y - py) + enc(X - px); px, py = X, Y
    return s

feats = json.load(open(out))["features"]
feats.sort(key=lambda f: (f["properties"]["STUSPS"] != "OR", f["properties"]["STUSPS"], f["properties"]["NAME"]))
lines = []
for f in feats:
    g = f["geometry"]
    polys = g["coordinates"] if g["type"] == "MultiPolygon" else [g["coordinates"]]
    rings = ", ".join('"' + ring(p[0]).replace("\\", "\\\\") + '"' for p in polys)
    lines.append(f'        CountyShape("{f["properties"]["NAME"]}", "{f["properties"]["STUSPS"]}", listOf({rings})),')

kt = """package gov.oregon.odem.signalprobe

// Made by rules/tools/make_counties.py from the US Census Bureau's cartographic boundary file
// cb_2023_us_county_500k (public domain), simplified to about 100 m. Do not edit by hand.

/** A county's outline: each part's outer ring as an encoded polyline (latitude, longitude; 1e-4 degrees). */
internal class CountyShape(val name: String, val state: String, val rings: List<String>)

internal object CountyShapes {
    val all: List<CountyShape> = listOf(
""" + "\n".join(lines) + """
    )
}
"""
open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "src", "commonMain", "kotlin", "gov", "oregon", "odem", "signalprobe", "CountyShapes.kt"), "w").write(kt)
print(len(feats), "counties")
