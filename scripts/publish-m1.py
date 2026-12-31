#!/usr/bin/env python3
"""Stage, SHA-256 verify, and publish feelime-ml M1 contextual reranker packs to ModelScope / HuggingFace."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import tempfile

VERSION = 'v0.4.1'
MODELSCOPE_REPO = 'feelime/pinyin-context'

EXPECTED = {
    'electra-rtd-m1-cpu.int8.onnx': (
        13_104_085,
        '98c9442df48432a54ea105a71c26fdb3f91e2731d282f506566a5c7949c87dbf',
    ),
    'electra-rtd-m1-webgpu.fp16.onnx': (
        25_095_836,
        '810c016f7a2f5658833267b39fcef2409bf4ff69ade8adf9109660e03082b334',
    ),
    'context.vocab': (
        109_540,
        '45bbac6b341c319adc98a532532882e91a9cefc0329aa57bac9ae761c27b291c',
    ),
}
OPTIONAL_FILES = ('feelime-m1-v0.4.1-release.zip', 'm1-v0.4.1-report.json')


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open('rb') as f:
        for chunk in iter(lambda: f.read(1 << 20), b''):
            h.update(chunk)
    return h.hexdigest()


def stage(source_dir: Path, dest: Path, license_file: Path | None = None):
    ver_dir = dest / VERSION
    ver_dir.mkdir(parents=True, exist_ok=True)

    meta_files = []
    for name, (exp_bytes, exp_sha) in EXPECTED.items():
        src = source_dir / name
        if not src.is_file():
            raise FileNotFoundError(f'Missing required M1 file: {src}')
        size = src.stat().st_size
        digest = sha256_file(src)
        if size != exp_bytes or digest != exp_sha:
            raise ValueError(f'Verification failed for {name}: size={size}, sha256={digest}')
        shutil.copyfile(src, ver_dir / name)
        meta_files.append({'file': f'{VERSION}/{name}', 'bytes': size, 'sha256': digest})

    for opt in OPTIONAL_FILES:
        src = source_dir / opt
        if src.is_file():
            shutil.copyfile(src, ver_dir / opt)
            meta_files.append({
                'file': f'{VERSION}/{opt}',
                'bytes': src.stat().st_size,
                'sha256': sha256_file(src),
            })

    if license_file and license_file.is_file():
        shutil.copyfile(license_file, dest / 'LICENSE')

    metainfo = {
        'id': 'pinyin-context-m1',
        'version': VERSION,
        'base_model': 'hfl/chinese-electra-180g-small-discriminator',
        'source': 'https://github.com/feelime/feelime-ml/releases/tag/v0.4.1',
        'license': 'GPL-3.0',
        'files': meta_files,
    }
    (ver_dir / 'metainfo.json').write_text(json.dumps(metainfo, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')

    readme = f"""---
license: gpl-3.0
language:
- zh
tags:
- onnx
- electra
- pinyin
- ime
- feelime
---

# Feelime 拼音语境重排模型（M1 {VERSION}）

本仓库分发 [Feelime](https://github.com/feelime/feelime) 端侧拼音语境重排模型 **M1 `{VERSION}`**（基于 `hfl/chinese-electra-180g-small-discriminator` 微调，训练代码与报告见 [feelime/feelime-ml](https://github.com/feelime/feelime-ml)）。

## 文件清单（`{VERSION}/`）

| 文件 | 大小 | SHA-256 | 用途 |
|---|---:|---|---|
| `electra-rtd-m1-cpu.int8.onnx` | 12.50 MiB | `98c9442d...9c87dbf` | 移动端 CPU INT8 推理 |
| `electra-rtd-m1-webgpu.fp16.onnx` | 23.93 MiB | `810c016f...082b334` | 移动端 WebGPU GPU / FP16 加速推理 |
| `context.vocab` | 107 KiB | `45bbac6b...27b291c` | 词表 |
| `feelime-m1-v0.4.1-release.zip` | 32.09 MiB | 见 `metainfo.json` | 完整发布归档（客户端一键下载包） |
| `m1-v0.4.1-report.json` | 2.2 KiB | 见 `metainfo.json` | 评测与导出报告 |

## 实测效果

- **Nova 5,736 句端到端重排**：`libfeelime` 纯词频 `45.43%` → **M1 `{VERSION}` `62.74%`（`+17.31%`）**
- **Android 真机推理耗时（12×32）**：骁龙 8 Gen 3 WebGPU FP16 `29.0 ms`（CPU INT8 `50.8 ms`）；天玑 8100 WebGPU FP16 `138.7 ms`（24×32）
- 在 Feelime 输入法「设置 → 推理加速」中可自动测速选用最优后端，或手动切换 GPU / CPU。
"""
    (dest / 'README.md').write_text(readme, encoding='utf-8')


def upload_modelscope(folder: Path, repo_id: str, token_path: Path):
    from modelscope.hub.api import HubApi, ModelScopeConfig
    with tempfile.TemporaryDirectory() as cred_tmp:
        ModelScopeConfig.path_credential = str(Path(cred_tmp) / 'credentials')
        token = token_path.read_text(encoding='utf-8').strip()
        api = HubApi(endpoint='https://www.modelscope.cn', token=token)
        api.create_repo(
            repo_id,
            visibility='public',
            license='GNU General Public License v3.0',
            exist_ok=True,
            create_default_config=False,
        )
        api.upload_folder(
            repo_id=repo_id,
            folder_path=str(folder),
            max_workers=3,
            commit_message=f'Publish Feelime M1 {VERSION} (CPU INT8 + WebGPU FP16)',
        )
        print(f'MODELSCOPE_OK: https://modelscope.cn/models/{repo_id}')


def upload_hf(folder: Path, repo_id: str, token: str):
    from huggingface_hub import HfApi
    api = HfApi(token=token)
    api.create_repo(repo_id=repo_id, repo_type='model', exist_ok=True, private=False)
    api.upload_folder(
        repo_id=repo_id,
        repo_type='model',
        folder_path=str(folder),
        commit_message=f'Publish Feelime M1 {VERSION} (CPU INT8 + WebGPU FP16)',
    )
    print(f'HF_OK: https://huggingface.co/{repo_id}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source_dir', type=Path, help='Directory containing v0.4.1 ONNX/vocab files')
    parser.add_argument('--license', type=Path, default=None, help='Optional LICENSE file to include')
    parser.add_argument('--modelscope', action='store_true', help='Upload to ModelScope')
    parser.add_argument('--modelscope-repo', default=MODELSCOPE_REPO)
    parser.add_argument('--modelscope-token', type=Path, default=Path.home() / '.config/feelime/modelscope.token')
    parser.add_argument('--hf-repo', default=None, help='Upload to HuggingFace repo (e.g. feelime/pinyin-context)')
    parser.add_argument('--hf-token-file', type=Path, default=Path.home() / '.config/feelime/huggingface.token')
    args = parser.parse_args()

    with tempfile.TemporaryDirectory() as tmp:
        staged = Path(tmp) / 'm1-pack'
        staged.mkdir()
        stage(args.source_dir, staged, args.license)
        print(f'Verified M1 {VERSION} artifacts cleanly')
        if args.modelscope:
            upload_modelscope(staged, args.modelscope_repo, args.modelscope_token)
        if args.hf_repo:
            token = os.environ.get('HF_TOKEN') or (
                args.hf_token_file.read_text(encoding='utf-8').strip() if args.hf_token_file.is_file() else ''
            )
            if not token:
                raise SystemExit(f'Missing HF token (set HF_TOKEN or create {args.hf_token_file})')
            upload_hf(staged, args.hf_repo, token)


if __name__ == '__main__':
    main()
