#!/usr/bin/env python3
"""Clipboard edit/undo and fresh-entry position through real native storage.

Uses generated clipboard copies on an isolated emulator; never clears a user's history.
"""
import html
import json
import os
import time
import os as _os, sys as _sys; _sys.path.insert(0, _os.path.dirname(_os.path.dirname(_os.path.abspath(__file__))))
import device_verify as d
from device_clipboard_suggestion_verify import capture, check, wait

E = d.devtools_eval


def click(selector):
    if selector in ('#phraseCardSave', '#phraseCardCancel', '#phraseCardClose'):
        # A DOM click skips focus/blur and the device's actual touch dispatch.
        d._DT_PID = None; d._dt_connect()
        rect = E("(() => {const r=document.querySelector(" + json.dumps(selector) +
                 ").getBoundingClientRect();return {x:r.x+r.width/2,y:r.y+r.height/2}})()")
        d.tap(*d.devtools_to_screen(rect['x'], rect['y']), .4)
        return True
    return E(f"document.querySelector({json.dumps(selector)}).click();true")


def draft(text):
    E("(() => { const i=document.getElementById('clipboardCardInput');"
      f"i.value={json.dumps(text)}; i.focus();i.setSelectionRange(i.value.length,i.value.length);"
      "i.dispatchEvent(new Event('input',{bubbles:true}));return true;})()")


def items():
    return E("window.__clipState?.items") or []


def main():
    if os.environ.get('FEELIME_DEVICE_NO_APP_RESET') == '1':
        raise SystemExit('clipboard edit gate requires an isolated emulator')
    d.prepare()
    d.devtools_eval_target('/settings/', 'call("setInputOption","clipboardSuggestion","1");true')
    E("FeelimeNative.selectMode('pinyin',Feelime.debugState().token);true")
    time.sleep(.5)
    d.clear_field()
    E("window.__clipOriginal=Feelime.onClipboard;Feelime.onClipboard=p=>{window.__clipState=p;__clipOriginal(p)};FeelimeNative.clearClipboard(Feelime.debugState().token);true")
    try:
        for _ in range(8):
            capture()
        click('#clipboardButton')
        wait(lambda: len(items()) == 8, 'eight real captures')
        before = items(); target = before[3]
        E("document.getElementById('panelList').scrollTop=10;true")
        scroll = E("document.getElementById('panelList').scrollTop")
        check('clipboard list has real overflow for scroll regression', scroll > 0)
        click(f'[data-item-id="{target["id"]}"] .panel-edit')
        full = '  编辑\n汉😀\t' * 500
        draft(full); click('#phraseCardSave')
        wait(lambda: any(i['id'] == target['id'] and i['text'] == full for i in items()), 'native save acknowledgment')
        check('save retains editor and complete Unicode draft', E("!document.getElementById('phraseCard').hidden") and E("document.getElementById('clipboardCardInput').value") == full)
        check('saved item preserves identity and position', items()[3]['id'] == target['id'])
        click('#phraseCardClose'); time.sleep(.3)
        check('editor return preserves list position', E("document.getElementById('panelList').scrollTop") == scroll)
        click(f'[data-item-id="{target["id"]}"] .panel-remove')
        wait(lambda: len(items()) == 7, 'single removal')
        check('single delete exposes undo in control bar', E("!document.getElementById('panelUndoDelete').hidden"))
        click('#panelUndoDelete'); wait(lambda: len(items()) == 8, 'undo')
        check('undo restores exact item at original position', items()[3]['id'] == target['id'] and items()[3]['text'] == full)
        check('undo is consumed and scroll retained', E("document.getElementById('panelUndoDelete').hidden") and E("document.getElementById('panelList').scrollTop") == scroll)
        click('#panelClose'); click('#clipboardButton');time.sleep(.3)
        check('external reentry always shows first item', E("document.getElementById('panelList').scrollTop") == 0)
        click(f'[data-item-id="{target["id"]}"] .panel-edit');draft('discard this draft');click('#phraseCardClose')
        check('X discards unsaved draft', items()[3]['text'] == full)
        click(f'[data-item-id="{target["id"]}"] .panel-edit');draft('')
        # Exercise pending native composition: Save/Paste must flush it before reading the draft.
        # The floating editor changes the WebView's screen origin.
        d._DT_PID = None; d._dt_connect()
        kb = d.key_geometry();d.type_word(kb, 'ni', wait=.2)
        wait(lambda: E("document.getElementById('clipboardCardInput').value"), 'redirected composition')
        click('#phraseCardCancel')
        wait(lambda: not E("!document.getElementById('phraseCard').hidden"), 'paste closes editor')
        pasted = html.unescape(d.field_text_retry() or '')
        check('paste flushes unfinished pinyin verbatim into host', pasted == 'ni')
        check('paste does not silently save draft', items()[3]['text'] == full)
        d.prepare();click('#clipboardButton');time.sleep(.5)
        persisted = E("[...document.querySelectorAll('#panelList .panel-text')].map(e=>e.textContent)")
        check('saved edit survives process restart', full in persisted)
        print('NATIVE CLIPBOARD EDIT/UNDO GREEN',flush=True)
    finally:
        E("if(window.__clipOriginal)Feelime.onClipboard=__clipOriginal;delete window.__clipOriginal;delete window.__clipState;true")


if __name__ == '__main__':
    main()
