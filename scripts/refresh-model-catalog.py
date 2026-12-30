#!/usr/bin/env python3
"""Refresh the offline models.dev directory with only the fields used for import and review."""
import gzip
import json
import sys
from pathlib import Path
from urllib.request import Request, urlopen

root = Path(__file__).resolve().parents[1]
snapshot = root / "app/src/main/assets/catalog/models-dev.bin"
limit = 16 * 1024 * 1024
if len(sys.argv) == 2:
    raw = Path(sys.argv[1]).read_bytes()
else:
    req = Request("https://models.dev/api.json", headers={"User-Agent": "Theta/Android"})
    with urlopen(req, timeout=30) as response:
        raw = response.read(limit + 1)
if len(raw) > limit:
    raise ValueError("Oversized model catalog")
data = json.loads(raw)
catalog = {}
for key, provider in data.items():
    entry = {k: provider[k] for k in ("name", "api", "npm") if k in provider}
    entry["models"] = {}
    for mid, model in provider.get("models", {}).items():
        fields = ("id", "name", "limit", "modalities", "status", "reasoning", "release_date")
        item = {k: model[k] for k in fields if k in model}
        if "provider" in model:
            route = model["provider"]
            item["provider"] = ({k: route[k] for k in ("npm", "api", "shape") if k in route}
                                if isinstance(route, dict) else None)
        cost = model.get("cost")
        if isinstance(cost, dict) and "input" in cost and "output" in cost:
            item["cost"] = {k: cost[k] for k in ("input", "output")}
        entry["models"][mid] = item
    if entry["models"]:
        catalog[key] = entry
if not all(k in catalog for k in ("openai", "anthropic", "google")):
    raise ValueError("Missing primary directories")
payload = json.dumps(catalog, separators=(",", ":"), sort_keys=True, ensure_ascii=False).encode()
snapshot.parent.mkdir(parents=True, exist_ok=True)
snapshot.write_bytes(gzip.compress(payload, mtime=0))
print(len(catalog), "directories,", snapshot.stat().st_size, "bytes")
