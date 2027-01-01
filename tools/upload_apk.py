"""Upload a new APK into Drive › CorpV3 Receipts › App via the Apps Script (resumable, 4 MB pieces)."""
import base64, json, os, ssl, sys, urllib.request

url, key, apk, name = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4]
ctx = ssl.create_default_context(cafile=os.path.expanduser("~/.ccr/ca-bundle.crt"))

def call(body):
    body["key"] = key
    req = urllib.request.Request(url, data=json.dumps(body).encode(), headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, context=ctx, timeout=300) as r:
        out = json.loads(r.read().decode())
    if not out.get("ok"):
        raise SystemExit("Drive error: " + str(out.get("error")))
    return out

data = open(apk, "rb").read()
size = len(data)
session = call({"action": "apkStart", "name": name, "size": size})["session"]
chunk = 4 * 1024 * 1024
off = 0
while off < size:
    piece = data[off:off + chunk]
    r = call({"action": "apkChunk", "session": session, "offset": off, "size": size,
              "data": base64.b64encode(piece).decode()})
    off += len(piece)
    print(f"{off}/{size} {'done' if r.get('done') else ''}", flush=True)
info = call({"action": "appinfo"})
print(json.dumps(info))
