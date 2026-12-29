#!/usr/bin/env python3
"""Stage and optionally publish the audited Mozc dictionary to ModelScope."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import tempfile

ROOT = Path(__file__).resolve().parents[1]
REPO = 'feelime/ime-data'
DATA = 'mozc/mozc.data'


def stage(folder):
    assets = ROOT / 'app/src/main/assets/engine-data'
    entry = json.loads((assets / 'MANIFEST.json').read_text())['files'][DATA]
    sources = json.loads((ROOT / 'third_party/manifest.json').read_text())['sources']
    source, = [item for item in sources if item['name'] == 'mozc']
    target = folder / DATA
    target.parent.mkdir()
    shutil.copyfile(assets / DATA, target)
    digest = hashlib.sha256(target.read_bytes()).hexdigest()
    if digest != entry['sha256'] or target.stat().st_size != entry['bytes']:
        raise ValueError('mozc.data does not match the app manifest')
    for notice in source['licenseFiles']:
        shutil.copyfile(ROOT / notice, target.parent / Path(notice).name)
    metadata = {'id': 'mozc', 'version': '1.0.0', 'source': source['origin'],
                'revision': source['revision'], 'license': source['license'],
                'files': [{'file': target.name, **entry}]}
    (target.parent / 'mozc-metainfo.json').write_text(json.dumps(metadata, indent=2) + '\n')
    (folder / 'README.md').write_text(f"""---
license: other
language:
- ja
---

# Feelime 日语输入词库

本数据集提供 [Mozc]({source['origin']}/tree/{source['revision']}) 的日语输入转换数据。
可用于复现 Feelime 的假名汉字转换结果和测试日语输入引擎。数据来自开源 Mozc 词典，
包含 IPAdic 和冲绳词典等来源，详情见随附的词典声明。

## 文件与使用方法

- `mozc/mozc.data` 是按 Feelime 的 mozc-android 构建流程生成的二进制数据，
  需要匹配版本的 Mozc 引擎读取。它不包含引擎程序，也不能作为文本词表导入。
- 在 Feelime 键盘管理中下载日语词库并启用日语键盘。开发者可从
  `mozc/mozc-metainfo.json` 获取上游版本、文件大小和校验值。
- 大小为 {entry['bytes']} 字节，SHA-256 为 `{digest}`。

## 许可与署名

请同时查阅 `mozc/mozc-BSD-3-Clause.txt` 和 `mozc/mozc-dictionary-notices.txt`。
再分发时请保留相应版权及许可声明。
""")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--upload', action='store_true')
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as tmp:
        folder = Path(tmp) / 'dataset'
        folder.mkdir()
        stage(folder)
        print('Verified mozc.data')
        if args.upload:
            from modelscope.hub.api import HubApi, ModelScopeConfig
            ModelScopeConfig.path_credential = str(Path(tmp) / 'credentials')
            token = (Path.home() / '.config/feelime/modelscope.token').read_text().strip()
            api = HubApi(endpoint='https://www.modelscope.cn', token=token)
            api.create_repo(REPO, repo_type='dataset', visibility='public', license='other',
                            exist_ok=True, create_default_config=False)
            api.upload_folder(repo_id=REPO, repo_type='dataset', folder_path=str(folder),
                              commit_message='Publish Mozc Japanese conversion data and notices')
            print(f'https://modelscope.cn/datasets/{REPO}')


if __name__ == '__main__':
    main()
