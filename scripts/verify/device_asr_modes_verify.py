#!/usr/bin/env python3
"""X-ASR recording modes and warm-restart regression on the production IME.

Select X-ASR and install its models first. The caller supplies FEELIME_PKG
and FEELIME_ADB_SERIAL and holds the normal per-device flock. No app data is
cleared. The test starts/stops the real microphone, preserves the recognition
mode, and checks model loads in each recording's own log window.
"""
import json
import os
from pathlib import Path
import time
os.environ.setdefault('FEELIME_DEVICE_NO_APP_RESET', '1')
import device_verify as d
import fv_common as c
import device_asr_production_verify as g

def main():
    assert c.launch_settings(with_fixtures=True), 'settings unavailable'
    r = g.settings_eval('({asr:lastState.asr,mic:lastState.mic,models:lastState.models})')
    assert r['asr']['engine'] == 'xasr', 'select X-ASR before running this regression'
    assert r['asr']['engineReady'], 'X-ASR set not ready'
    assert r['mic']['granted'], 'microphone permission missing'
    original = r['asr']
    d.shell('logcat -c')
    point = None
    evidence = []
    try:
        for index, mode in enumerate(['streaming_only', 'final_only', 'final_only', 'two_pass']):
            d.shell(f'am start -n {d.PKG}/com.feelime.ime.SetupActivity --ez com.feelime.ime.extra.SHOW_DEBUG_FIXTURES true')
            time.sleep(0.5)
            g.settings_eval("call('setAsrRecognitionMode'," + json.dumps(mode) + '); true')
            time.sleep(0.5)
            models = g.settings_eval('lastState.models')
            assert len(models) == 2
            assert g.settings_eval('lastState.asr.engineReady'), 'models for this recognition mode are missing'
            wanted = 2 if mode == 'two_pass' else 1
            assert len(next((x for x in models if x['id'] == 'xasr-set'))['members']) == wanted
            c.launch_settings(with_fixtures=True)
            for _ in range(5):
                bounds = d.field_bounds()
                if bounds:
                    d.tap((bounds[0] + bounds[2]) / 2, (bounds[1] + bounds[3]) / 2, 0.5)
                    break
                d.shell('input swipe 540 1750 540 650 220')
                time.sleep(0.3)
            kb = d.fresh_kb()
            assert kb, 'keyboard unavailable'
            d.shell('logcat -c')
            point = g.start_voice(90)
            time.sleep(0.5)
            stopped, state = g.stop_voice(point)
            point = None
            print('SMOKE', mode, 'stopped', stopped, flush=True)
            assert stopped
            raw = d.shell('logcat -d -v brief -s FeelimeAsr:I FeelimeFinalPass:W AndroidRuntime:E *:S')
            loads = [x for x in raw.splitlines() if 'Models ready' in x]
            print('LOADS', mode, loads, flush=True)
            if index > 0:
                assert len(loads) == (0 if index == 2 else 1), 'unexpected cache reload count'
            assert 'FATAL EXCEPTION' not in raw
            if os.environ.get('FEELIME_ASR_MODES_OUTPUT'):
                memory = []
                for _ in range(3):
                    memory.append(d.shell('dumpsys meminfo ' + d.PKG))
                    time.sleep(0.5)
                evidence.append(dict(mode=mode, loads=loads, memory=memory))
                Path(os.environ['FEELIME_ASR_MODES_OUTPUT']).write_text(
                    json.dumps(evidence, ensure_ascii=False, indent=2) + '\n')
            d.shell(f'am start -n {d.PKG}/com.feelime.ime.SetupActivity')
            time.sleep(0.5)
            g.settings_eval("window.FeelimeSettings.showPage('voice'); true")
        print('PASS X-ASR all modes and warm final-only restart', flush=True)
    finally:
        if point is not None:
            g.stop_voice(point)
        g.settings_eval("call('setAsrRecognitionMode'," + json.dumps(original.get('mode', 'two_pass')) + '); true')
if __name__ == '__main__':
    main()
