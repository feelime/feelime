#!/usr/bin/env python3
"""System clipboard -> first-show hint -> paste, deletion and cold-process dedupe.

Run on a resettable debug emulator; this writes generated system clipboard data.
"""
import sys,os,time,json,html,re
sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
import os as _os, sys as _sys; _sys.path.insert(0, _os.path.dirname(_os.path.dirname(_os.path.abspath(__file__))))
import device_verify as d
from device_panel_verify import setup_tap_desc
E=d.devtools_eval
S=lambda x:d.devtools_eval_target('/settings/',x)
def check(name,ok):
    print(('PASS ' if ok else 'FAIL ')+name,flush=True)
    assert ok,name
def wait(fn,label,seconds=20):
    end=time.monotonic()+seconds
    while time.monotonic()<end:
        v=fn()
        if v:return v
        time.sleep(.3)
    raise AssertionError('timeout '+label)
def capture():
    d.ensure_keyboard_down()
    for i in range(7):
        if setup_tap_desc('feelime-clipboard-seed',wait=.5):break
        d.shell('input swipe 540 1750 540 650 220');time.sleep(.4)
    else:raise AssertionError('seed button unavailable')
    # Return to the known fixture using the same scroll logic as the panel suite.
    bounds=d.remember_field(d.visible_field_bounds())
    if bounds:d.tap((bounds[0]+bounds[2])/2,(bounds[1]+bounds[3])/2,1.2)
    d.ensure_keyboard_up()
    hint=wait(lambda:E('document.getElementById("clipboardSuggestion")?.textContent'),'one-shot clipboard hint')
    check('first show offers current copied content',hint.startswith('feelime-clip-'))
    return hint


def main():
    if os.environ.get("FEELIME_DEVICE_NO_APP_RESET") == "1":
        raise SystemExit("clipboard suggestion gate requires an isolated emulator")
    d.prepare()
    S('call("setInputOption","clipboardSuggestion","1");true');time.sleep(.5)
    E('FeelimeNative.selectMode("pinyin",Feelime.debugState().token);true');time.sleep(.6)
    d.clear_field()
    E('window.__seenIds=[];window.__clipOriginal=Feelime.onClipboard;Feelime.onClipboard=p=>{if(p.suggestion)__seenIds.push(p.suggestion.id);__clipOriginal(p)};true')
    try:
        first=capture()
        E('document.getElementById("clipboardSuggestion").click();true');time.sleep(.8)
        check('hint click pastes complete system copy',html.unescape(d.field_text() or '')==first)
        d.ensure_keyboard_down();d.ensure_keyboard_up()
        check('reopening does not repeat consumed copy',E('!document.getElementById("clipboardSuggestion")'))
        d.clear_field()
        second=capture();check('new copy creates a new suggestion',second!=first)
        newest=E('__seenIds.slice(-1)[0]');assert newest
        d.ensure_keyboard_down();d.ensure_keyboard_up()
        check('unselected suggestion is also only for first opening',E('!document.getElementById("clipboardSuggestion")'))
        E('FeelimeNative.removeClipboard('+json.dumps(newest)+',Feelime.debugState().token);true');time.sleep(.7)
        d.ensure_keyboard_down();d.ensure_keyboard_up()
        check('deleting newest history cannot re-suggest an older copy',E('!document.getElementById("clipboardSuggestion")'))
        third=capture()
        E('document.getElementById("clipboardSuggestion").click();true');time.sleep(.5)
        d.prepare()
        check('process restart cannot repeat the same system copy',E('!document.getElementById("clipboardSuggestion")'))
        print('NATIVE CLIPBOARD EXPERIENCE GREEN',flush=True)
    finally:
        E('if(window.__clipOriginal)Feelime.onClipboard=__clipOriginal;delete window.__clipOriginal;delete window.__seenIds;true')


if __name__ == "__main__":
    main()
