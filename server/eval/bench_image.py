"""Time image requests against llama-server: cold image encode vs cached. Usage: bench_image.py <url> <png> <long_edge>..."""
import os, sys, json, base64, io, time, urllib.request
from PIL import Image
url, png = sys.argv[1], sys.argv[2]
def call(img_b64, q):
    parts = [{"type": "text", "text": "Screen below."},
             {"type": "image_url", "image_url": {"url": "data:image/png;base64," + img_b64}}]
    qp = {"type": "text", "text": q}
    parts = [qp] + parts if os.environ.get("ORDER") == "old" else parts + [qp]  # old = command before screen
    body = {"model": "m", "temperature": 0, "max_tokens": 40, "cache_prompt": True, "messages": [
        {"role": "system", "content": "You operate a phone. Be brief. " * 40}, {"role": "user", "content": parts}]}
    t = time.time()
    r = json.load(urllib.request.urlopen(urllib.request.Request(url + "/chat/completions", json.dumps(body).encode(), {"content-type": "application/json"}), timeout=180))
    return int((time.time() - t) * 1000), r["usage"]["prompt_tokens"], r["timings"]["cache_n"]
for edge in map(int, sys.argv[3:]):
    im = Image.open(png).convert("RGB"); k = edge / max(im.size)
    im = im.resize((int(im.width * k), int(im.height * k)), Image.LANCZOS)
    buf = io.BytesIO(); im.save(buf, "PNG"); b = base64.b64encode(buf.getvalue()).decode()
    # perturb one pixel so the image is not cached from earlier runs
    print(edge, im.size, len(buf.getvalue()) // 1024, "KB",
          "cold(ms,prompt,cached)=", call(b, "What is the title? Answer briefly."),
          "other-question=", call(b, "How many items are listed? Answer briefly."))
