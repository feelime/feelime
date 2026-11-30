#!/usr/bin/env python3
"""Generate skill discovery, built-in key facts and a valid ABCD example from keyboard.js.

--check verifies packaged data without modifying it. Skill prose stays in SKILL.md/references.
"""
import argparse
import json
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
PACK = ROOT / 'app/src/main/assets/agent-skills'


def encoded(value):
    return json.dumps(value, ensure_ascii=False, indent=2) + '\n'


def generated():
    # Only evaluate trusted object literals from the checked-in keyboard source.
    script = r'''
const fs=require('fs'),vm=require('vm');
const source=fs.readFileSync(process.argv[1],'utf8');
function value(name){
  const marker='const '+name+' = ';
  const start=source.indexOf(marker);
  if(start<0)throw Error('missing '+name);
  const from=start+marker.length,end=source.indexOf('\n    };',from);
  if(end<0)throw Error('missing object end for '+name);
  return vm.runInNewContext('('+source.slice(from,end+6)+')',{}, {timeout:1000});
}
console.log(JSON.stringify({qwerty:value('LAYOUTS').qwerty,cnAlts:value('CN_ALTS')}));
'''
    source = json.loads(subprocess.check_output(
        ['node', '-e', script, str(ROOT / 'app/src/main/assets/keyboard/keyboard.js')], text=True))
    qwerty = source['qwerty']
    rows = [row if isinstance(row, str) else row['keys'] for row in qwerty['rows']]
    assert ''.join(rows) == 'qwertyuiopasdfghjklzxcvbnm'
    positional = [[qwerty['alts'][char] for char in row] for row in rows]
    facts = {
        'source': 'app/src/main/assets/keyboard/keyboard.js: LAYOUTS.qwerty / CN_ALTS',
        'rows': rows, 'englishAltsByLetter': qwerty['alts'], 'chineseAltsByLetter': source['cnAlts'],
        'englishAltsByPosition': positional,
        'usage': '按字母保留用 ByLetter；首行数字、后两行符号用 ByPosition。直出键 altText 只显示，需另配 up 等实际动作。',
    }
    def text(value): return {'type': 'text', 'text': value}
    letters = ['abcdefghij', 'klmnopqrs', 'tuvwxyz']
    example = {'formatVersion': 2, 'rows': []}
    for index, row in enumerate(letters):
        keys = [dict(id='k_'+char, label=char, altText=alt, tap=text(char), up=text(alt))
                for char, alt in zip(row, positional[index])]
        if index == 2:
            keys.append(dict(id='k_backspace', label='退格', tap={'type': 'edit', 'name': 'backspace'}))
        example['rows'].append(dict(id='r'+str(index+1), keys=keys))
    example['rows'].append(dict(id='r4', keys=[
        dict(id='b_sym', label='123', tap={'type': 'system', 'name': 'symbols'}, hold={'type': 'system', 'name': 'numpad'}),
        dict(id='b_dot', label='.', tap=text('.')),
        dict(id='k_space', label='空格', width=3, tap=text(' ')),
        dict(id='b_ime', label='中/英', tap={'type': 'system', 'name': 'imeSwitch'}),
        dict(id='b_enter', label='回车', tap={'type': 'edit', 'name': 'enter'}),
    ]))
    output = {
        PACK / 'keyboard-design/references/builtin-qwerty.json': encoded(facts),
        PACK / 'keyboard-design/references/alphabet-direct.json': encoded(example),
    }
    skills = []
    for directory in sorted(path for path in PACK.iterdir() if path.is_dir()):
        entry = directory / 'SKILL.md'
        front = entry.read_text().split('---', 2)[1]
        fields = dict(re.findall(r'^(name|description):\s*(.+)$', front, re.M))
        assert fields['name'] == directory.name and re.fullmatch(r'[a-z0-9-]{1,63}', directory.name)
        files = {str(path.relative_to(directory)) for path in directory.rglob('*') if path.is_file()}
        files.update(str(path.relative_to(directory)) for path in output if path.is_relative_to(directory))
        # References must be discoverable and point to packaged files.
        for path in directory.rglob('*.md'):
            for link in re.findall(r'\]\(([^)]+)\)', path.read_text()):
                target = path.parent / link
                assert target.is_file() or target in output, (path, link)
        skills.append(dict(name=fields['name'], description=fields['description'], files=sorted(files)))
    output[PACK / 'index.json'] = encoded(dict(skills=skills))
    return output


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check', action='store_true')
    args = parser.parse_args()
    stale = []
    for path, content in generated().items():
        if args.check:
            if not path.is_file() or path.read_text() != content:
                stale.append(str(path.relative_to(ROOT)))
        else:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content)
    if stale:
        print('Stale skill assets; run scripts/generate-agent-skills.py:\n'+'\n'.join(stale), file=sys.stderr)
        return 1
    print('Agent skills and built-in references are current')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
