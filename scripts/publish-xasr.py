#!/usr/bin/env python3
"""Publish only the two X-ASR packs from a local feelime/distribution mirror."""
import argparse
import gzip
import hashlib
import json
from pathlib import Path
import shutil
import tempfile

ROOT = Path(__file__).resolve().parents[1]
REPO = 'feelime/X-ASR'
CHANNELS = {'asr-xasr-streaming': 'asr-xasr-punct-streaming',
            'asr-xasr-final': 'asr-xasr-punct-final'}


def stage(source, dest):
    models = json.loads((ROOT / 'models/manifest.json').read_text())['models']
    upstream = json.loads((ROOT / 'third_party/xasr-models.json').read_text())
    shutil.copyfile(ROOT / upstream['licenseText'], dest / 'LICENSE')
    card = ['---', 'license: apache-2.0', 'language:', '- zh', '- en', '---', '',
            '# Feelime 中英离线语音识别模型', '',
            '本仓库为 Feelime 输入法分发 [X-ASR](https://github.com/Gilgamesh-J/X-ASR) '
            '自带标点的中英双语 INT8 模型，由 k2-fsa/sherpa-onnx 发布。原模型权重未修改。', '',
            '在 Feelime 的语音识别设置里选择 X-ASR，下载源选择 ModelScope 或自动探测。'
            '编码器经 gzip 压缩并分卷，应用会按编号拼接、校验并解压。'
            '从电脑导入时请下载以下上游完整归档，保留 tar.bz2 格式。', '']
    for role, channel in CHANNELS.items():
        model, = [m for m in models if m['role'] == role]
        origin, = [m for m in upstream['models'] if m['id'] == model['id']]
        title = '流式' if role.endswith('streaming') else '整句'
        card.append(f"- [{title}模型原始归档]({origin['upstream']}) · `{channel}/`")
        folder = dest / channel
        folder.mkdir()
        for f in model['files']:
            count = f.get('downloadParts', 1)
            names = [f['downloadPath'] + (f'.part{i+1:02d}' if count > 1 else '') for i in range(count)]
            for name in names:
                if Path(name).name != name:
                    raise ValueError(name)
                shutil.copyfile(source / channel / name, folder / name)
            data = b''.join((folder / name).read_bytes() for name in names)
            if f.get('gunzip'):
                verify(data, f['downloadBytes'], f['downloadSha256'], names)
                data = gzip.decompress(data)
            verify(data, f['bytes'], f['sha256'], names)
            del data
        (folder / 'metainfo.json').write_text(json.dumps(
            {k: model[k] for k in ('id', 'role', 'version', 'files')}, indent=2) + '\n')
    (dest / 'README.md').write_text('\n'.join(card) + '\n')


def verify(data, size, digest, names):
    if len(data) != size or hashlib.sha256(data).hexdigest() != digest:
        raise ValueError(f'Invalid model files: {names}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('mirror', type=Path)
    parser.add_argument('--upload', action='store_true', help='publish to ModelScope after verification')
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as tmp:
        folder = Path(tmp) / 'packs'
        folder.mkdir()
        stage(args.mirror, folder)
        print('Verified both X-ASR packs', flush=True)
        if args.upload:
            from modelscope.hub.api import HubApi, ModelScopeConfig
            ModelScopeConfig.path_credential = str(Path(tmp) / 'credentials')
            token = (Path.home() / '.config/feelime/modelscope.token').read_text().strip()
            api = HubApi(endpoint='https://www.modelscope.cn', token=token)
            api.create_repo(REPO, visibility='public', license='Apache License 2.0',
                            exist_ok=True, create_default_config=False)
            api.upload_folder(repo_id=REPO, folder_path=str(folder), max_workers=3,
                              commit_message='Publish verified X-ASR INT8 streaming and offline packs')
            print(f'https://modelscope.cn/models/{REPO}')


if __name__ == '__main__':
    main()
