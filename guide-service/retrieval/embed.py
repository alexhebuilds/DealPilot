"""本地 BGE 编码器。仅读取已下载的模型，按行接收 JSON。"""
import json
import os
import sys
from pathlib import Path

os.environ.update(HF_HUB_OFFLINE="1", TRANSFORMERS_OFFLINE="1",
                  HF_HUB_DISABLE_TELEMETRY="1", TOKENIZERS_PARALLELISM="false")
import torch
from sentence_transformers import SentenceTransformer

torch.set_num_threads(3)
folder = Path.home() / ".cache/huggingface/hub/models--BAAI--bge-small-zh-v1.5/snapshots"
path = os.getenv("GUIDE_BGE_PATH") or next(str(p.parent) for p in folder.glob("*/model.safetensors"))
model = SentenceTransformer(path, device="cpu", local_files_only=True)
for line in sys.stdin:
    texts = json.loads(line)
    vectors = model.encode(texts, normalize_embeddings=True, show_progress_bar=False)
    print(json.dumps(vectors.tolist(), separators=(",", ":")), flush=True)
