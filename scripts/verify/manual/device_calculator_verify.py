#!/usr/bin/env python3
"""Real toolbar -> decimal calculator -> host editor, native prefs and notices."""
import html
import json
import os
import time
import os as _os, sys as _sys; _sys.path.insert(0, _os.path.dirname(_os.path.dirname(_os.path.abspath(__file__))))
import device_verify as d
from device_clipboard_suggestion_verify import check, wait

E = d.devtools_eval


def tap(selector, settle=.2):
    d._DT_PID = None; d._dt_connect()
    point = E("(() => { const el=document.querySelector(" + json.dumps(selector) +
              "); if(!el)return null;const r=el.getBoundingClientRect();return {x:r.x+r.width/2,y:r.y+r.height/2,w:r.width}})()")
    assert point and point['w'], 'visible target: ' + selector
    d.tap(*d.devtools_to_screen(point['x'], point['y']), settle)


def prepare_toolbar():
    d.prepare()
    if E("!!document.querySelector('#clipboardHintBar:not([hidden])')"):
        tap('#clipboardHintClose')


def expression(value):
    tap('[data-calc="C"]')
    for key in value:
        tap('[data-calc=' + json.dumps(key, ensure_ascii=False) + ']', .06)


def host():
    return html.unescape(d.field_text_retry() or '')


def main():
    if os.environ.get('FEELIME_DEVICE_NO_APP_RESET') == '1':
        raise SystemExit('calculator gate requires an isolated emulator')
    prepare_toolbar(); d.clear_field()
    state = E('Feelime.debugState()')
    layout = json.dumps({'left':state['toolbarLeft'], 'right':state['toolbarRight']})
    try:
        # Real long press on a toolbar tool, real pool tap, real Done button.
        if 'calculator' not in state['toolbarLeft'] + state['toolbarRight']:
            d._DT_PID = None; d._dt_connect()
            r=E('(()=>{const r=document.getElementById("mic").getBoundingClientRect();return {x:r.x+r.width/2,y:r.y+r.height/2}})()')
            x,y=d.devtools_to_screen(r['x'],r['y'])
            d.shell(f'input swipe {x} {y} {x} {y} 550');time.sleep(.4)
            check('calculator: toolbar long press opens editing', E('document.body.classList.contains("toolbar-edit")'))
            E('document.getElementById("toolCalculator").scrollIntoView({block:"nearest"});true')
            tap('#toolCalculator');tap('#toolbarEditDone')
        tap('#toolCalculator')
        check('calculator: optional tool opens full panel', E('!document.getElementById("calculatorLayer").hidden'))
        check('calculator: all keys respect keyboard safe padding', E("(() => {const kb=document.getElementById('softKeyboard'),r=kb.getBoundingClientRect(),s=getComputedStyle(kb);return [...document.querySelectorAll('.calc-key')].every(k=>{const b=k.getBoundingClientRect();return b.bottom<=r.bottom-parseFloat(s.paddingBottom)+1 && b.top>=r.top+parseFloat(s.paddingTop)-1})})()"))
        expression('(0.1+0.2)×3')
        check('calculator: parentheses and decimal arithmetic', E('document.getElementById("calculatorResult").textContent')=='0.9')
        check('calculator: both output buttons are visible', E("['calculatorInsert','calculatorInsertExpression'].every(id=>document.getElementById(id).getBoundingClientRect().width>0)"))
        tap('#calculatorInsert',.5)
        check('calculator: only result reaches host', host()=='0.9')
        check('calculator: toolbar is restored after insertion', E('!document.getElementById("candidateBar").hidden'))
        d.clear_field();tap('#toolCalculator');tap('#calculatorInsertExpression',.5)
        check('calculator: expression and result reach host', host()=='(0.1 + 0.2) × 3 = 0.9')
        d.clear_field();tap('#toolCalculator');expression('1÷3×3−1')
        check('calculator: fractional chain cancels exactly', E('document.getElementById("calculatorResult").textContent')=='0' and E('document.getElementById("calculatorApprox").hidden'))
        expression('1÷0')
        check('calculator: division by zero cannot insert', E("['calculatorInsert','calculatorInsertExpression'].every(id=>document.getElementById(id).disabled)"))
        tap('#calculatorClose')
        prepare_toolbar();tap('#toolCalculator')
        check('calculator: toolbar item and both output actions survive restart', E("!document.getElementById('calculatorLayer').hidden && ['calculatorInsert','calculatorInsertExpression'].every(id=>document.getElementById(id).getBoundingClientRect().width>0)"))
        tap('#calculatorClose')
        E("window.__noticeTime={start:performance.now()};window.__noticeObserver=new MutationObserver(()=>{if(!document.getElementById('toast').classList.contains('open'))__noticeTime.elapsed=performance.now()-__noticeTime.start});__noticeObserver.observe(document.getElementById('toast'),{attributes:true,attributeFilter:['class']});Feelime.showToast('长提示自动换行，并根据显示行数适当延长停留。'.repeat(8));true")
        bounds=E("(()=>{const e=document.getElementById('toast');const r=e.getBoundingClientRect();return {width:r.width,window:innerWidth,wrap:getComputedStyle(e).whiteSpace}})()")
        check('notice: long text wraps within keyboard width', bounds['width']<=bounds['window'] and bounds['wrap']=='normal')
        elapsed=wait(lambda:E('window.__noticeTime.elapsed'),'notice closes')
        check('notice: long text stays up to 50 percent longer', 2300 <= elapsed <= 2700)
        E('window.__noticeObserver.disconnect();delete window.__noticeObserver;delete window.__noticeTime;true')
        print('NATIVE CALCULATOR/NOTICE GREEN',flush=True)
    finally:
        E('FeelimeNative.setQuickPref("toolbarLayout",'+json.dumps(layout)+',Feelime.debugState().token);true')


if __name__ == '__main__':
    main()
