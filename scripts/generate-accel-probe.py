#!/usr/bin/env python3
"""Generate compact Transformer probe ONNX models (INT8 for CPU, FP16 for WebGPU/NPU).

Architecture mirrors ELECTRA-small (Gather + LayerNorm + Multi-Head Attention + FFN + GELU + RTD head),
using 2 independent encoder layers (H=128, 4 heads, FFN=512) at 24x32 so every linear projection is
100% quantized to INT8 without weight-sharing quirks, while keeping zipped APK overhead under 1 MiB.
"""
from __future__ import annotations

import math
import sys
import zipfile
from pathlib import Path

WORK_DIR = Path.home() / "tmp" / "feelime-accel"
WORK_DIR.mkdir(parents=True, exist_ok=True)
if "--quant" in sys.argv:
    sys.path.insert(0, str(WORK_DIR / "pydeps"))
else:
    sys.path.append(str(WORK_DIR / "pydeps1"))

OUT_DIR = Path(__file__).resolve().parents[1] / "app/src/main/assets/accel"
TMP_FP32 = WORK_DIR / "probe_fp32.onnx"
BATCH, SEQ = 24, 32


def export_fp32_and_fp16():
    import onnx
    import torch
    from torch import nn

    torch.manual_seed(2026)

    class EncoderLayer(nn.Module):
        def __init__(self, hidden: int, heads: int, ffn: int):
            super().__init__()
            self.heads = heads
            self.d_head = hidden // heads
            self.q = nn.Linear(hidden, hidden)
            self.k = nn.Linear(hidden, hidden)
            self.v = nn.Linear(hidden, hidden)
            self.o = nn.Linear(hidden, hidden)
            self.ln1 = nn.LayerNorm(hidden, eps=1e-5)
            self.fc1 = nn.Linear(hidden, ffn)
            self.fc2 = nn.Linear(ffn, hidden)
            self.ln2 = nn.LayerNorm(hidden, eps=1e-5)
            self.act = nn.GELU(approximate="tanh")

        def forward(self, x: torch.Tensor, ext_mask: torch.Tensor) -> torch.Tensor:
            b, t, h = x.shape
            q = self.q(x).view(b, t, self.heads, self.d_head).transpose(1, 2)
            k = self.k(x).view(b, t, self.heads, self.d_head).transpose(1, 2)
            v = self.v(x).view(b, t, self.heads, self.d_head).transpose(1, 2)
            scale = 1.0 / math.sqrt(self.d_head)
            attn = torch.matmul(q, k.transpose(-1, -2)) * scale + ext_mask
            probs = torch.softmax(attn, dim=-1)
            ctx = torch.matmul(probs, v).transpose(1, 2).reshape(b, t, h)
            x = self.ln1(x + self.o(ctx))
            x = self.ln2(x + self.fc2(self.act(self.fc1(x))))
            return x

    class ProbeNet(nn.Module):
        def __init__(self, vocab: int = 64, hidden: int = 128, heads: int = 4, ffn: int = 512, layers: int = 2, use_fp16: bool = False):
            super().__init__()
            self.use_fp16 = use_fp16
            self.tok_emb = nn.Embedding(vocab, hidden)
            self.pos_emb = nn.Embedding(SEQ, hidden)
            self.emb_ln = nn.LayerNorm(hidden, eps=1e-5)
            self.blocks = nn.ModuleList([EncoderLayer(hidden, heads, ffn) for _ in range(layers)])
            self.head = nn.Linear(hidden, 1)
            if use_fp16:
                self.half()

        def forward(self, input_ids: torch.Tensor, attention_mask: torch.Tensor) -> torch.Tensor:
            pos = torch.arange(SEQ, dtype=torch.long, device=input_ids.device).unsqueeze(0)
            x = self.emb_ln(self.tok_emb(input_ids) + self.pos_emb(pos))
            if self.use_fp16:
                ext_mask = (1.0 - attention_mask.half())[:, None, None, :] * torch.tensor(-10000.0, dtype=torch.float16)
            else:
                ext_mask = (1.0 - attention_mask)[:, None, None, :] * (-10000.0)
            for blk in self.blocks:
                x = blk(x, ext_mask)
            out = self.head(x).squeeze(-1)
            return out.float() if self.use_fp16 else out

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    TMP_FP32.parent.mkdir(parents=True, exist_ok=True)

    dummy_ids = torch.arange(BATCH * SEQ, dtype=torch.long).view(BATCH, SEQ) % 64
    dummy_msk = torch.ones((BATCH, SEQ), dtype=torch.float32)

    base = ProbeNet(use_fp16=False).eval()
    sd = {k: v.clone() for k, v in base.state_dict().items()}

    with torch.no_grad():
        torch.onnx.export(
            base, (dummy_ids, dummy_msk), str(TMP_FP32),
            input_names=["input_ids", "attention_mask"],
            output_names=["logits"],
            opset_version=17,
            do_constant_folding=True,
            dynamo=False,
        )
    onnx.save(onnx.shape_inference.infer_shapes(onnx.load(str(TMP_FP32))), str(TMP_FP32))

    fp16_net = ProbeNet(use_fp16=True).eval()
    fp16_net.load_state_dict({k: v.half() for k, v in sd.items()})
    p_fp16 = OUT_DIR / "probe_fp16.onnx"
    with torch.no_grad():
        torch.onnx.export(
            fp16_net, (dummy_ids, dummy_msk), str(p_fp16),
            input_names=["input_ids", "attention_mask"],
            output_names=["logits"],
            opset_version=17,
            do_constant_folding=True,
            dynamo=False,
        )
    onnx.save(onnx.shape_inference.infer_shapes(onnx.load(str(p_fp16))), str(p_fp16))
    # Clean old filenames if present
    for old in ("probe_12x32_fp16.onnx", "probe_12x32_int8.onnx"):
        (OUT_DIR / old).unlink(missing_ok=True)
    print(f"Exported FP32={TMP_FP32.stat().st_size/1024:.1f} KB, FP16={p_fp16.stat().st_size/1024:.1f} KB")


def quantize_and_verify():
    import collections
    import numpy as np
    import onnx
    import onnxruntime as ort
    from onnxruntime.quantization import QuantType, quantize_dynamic

    p_int8 = OUT_DIR / "probe_int8.onnx"
    p_fp16 = OUT_DIR / "probe_fp16.onnx"
    quantize_dynamic(
        str(TMP_FP32),
        str(p_int8),
        weight_type=QuantType.QInt8,
        per_channel=True,
        op_types_to_quantize=["MatMul", "Gemm"],
    )

    m8 = onnx.load(str(p_int8))
    ops = collections.Counter(n.op_type for n in m8.graph.node)
    print("INT8 ops:", {k: ops[k] for k in ("MatMulInteger", "DynamicQuantizeLinear", "MatMul") if ops[k]})

    ids = (np.arange(BATCH * SEQ, dtype=np.int64).reshape(BATCH, SEQ) * 7 + 3) % 64
    msk = np.ones((BATCH, SEQ), dtype=np.float32)
    feed = {"input_ids": ids, "attention_mask": msk}

    ref = ort.InferenceSession(str(TMP_FP32), providers=["CPUExecutionProvider"]).run(None, feed)[0]
    out_i8 = ort.InferenceSession(str(p_int8), providers=["CPUExecutionProvider"]).run(None, feed)[0]
    out_f16 = ort.InferenceSession(str(p_fp16), providers=["CPUExecutionProvider"]).run(None, feed)[0]

    for tag, out in [("INT8 vs FP32", out_i8), ("FP16 vs FP32", out_f16), ("FP16 vs INT8", out_f16)]:
        base = ref if "FP32" in tag else out_i8
        cos = float(np.dot(out.ravel(), base.ravel()) / (np.linalg.norm(out) * np.linalg.norm(base) + 1e-12))
        max_err = float(np.abs(out - base).max())
        print(f"  {tag:14s}: cos={cos:.6f} max_err={max_err:.5f} finite={np.isfinite(out).all()}")

    zpath = WORK_DIR / "probe_size_check.zip"
    with zipfile.ZipFile(zpath, "w", compression=zipfile.ZIP_DEFLATED) as z:
        z.write(p_int8, p_int8.name)
        z.write(p_fp16, p_fp16.name)
    print(f"Raw: int8={p_int8.stat().st_size/1024:.1f} KB, fp16={p_fp16.stat().st_size/1024:.1f} KB | Zipped total={zpath.stat().st_size/1024:.1f} KB")
    zpath.unlink(missing_ok=True)


if __name__ == "__main__":
    if "--quant" in sys.argv:
        quantize_and_verify()
    else:
        export_fp32_and_fp16()
