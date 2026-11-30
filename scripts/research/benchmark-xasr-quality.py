#!/usr/bin/env python3
"""Replay referenced WAVs with the pinned native build; JSONL stays private.

This measures model accuracy on a host, not Android performance. Cases are
JSON objects with id, wav, expected, group. Hotword files contain the exact
protocol exported by the production Kotlin encoder, not hand-tokenized text.
"""
import argparse
import hashlib
import json
from pathlib import Path
import time
import wave
import numpy as np
import sherpa_onnx


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--cases', type=Path, required=True)
    p.add_argument('--config', type=Path, required=True)
    p.add_argument('--output', type=Path, required=True)
    a = p.parse_args()
    assert sherpa_onnx.__version__ == '1.13.6-feelime-context1'
    cases = json.loads(a.cases.read_text())
    configs = json.loads(a.config.read_text())
    a.output.parent.mkdir(parents=True, exist_ok=True)
    with a.output.open('w') as output:
        for variant in configs:
            for mode in ['streaming', 'final']:
                root = Path(variant[mode])
                common = dict(num_threads=1 if mode == 'streaming' else 2,
                              decoding_method='modified_beam_search_context',
                              max_active_paths=16, hotwords_score=1.5,
                              modeling_unit='bpe', bpe_vocab=variant['vocab'])
                prefix = '' if mode == 'streaming' else '-epoch-99-avg-1'
                args = dict(tokens=str(root / 'tokens.txt'),
                            encoder=str(root / f'encoder{prefix}.int8.onnx'),
                            decoder=str(root / f'decoder{prefix}.onnx'),
                            joiner=str(root / f'joiner{prefix}.int8.onnx'), **common)
                recognizer = (sherpa_onnx.OnlineRecognizer.from_transducer(model_type='zipformer2', **args)
                              if mode == 'streaming' else sherpa_onnx.OfflineRecognizer.from_transducer(**args))
                for bias, hot in [('none', ''), ('configured', Path(variant['hotwords']).read_text().strip())]:
                    for case in cases:
                        path = Path(case['wav'])
                        with wave.open(str(path), 'rb') as w:
                            assert (w.getframerate(), w.getnchannels(), w.getsampwidth()) == (16000, 1, 2)
                            samples = np.frombuffer(w.readframes(w.getnframes()), np.int16).astype(np.float32) / 32768
                        start = time.perf_counter()
                        stream = recognizer.create_stream(hot)
                        if mode == 'streaming':
                            for i in range(0, len(samples), 1600):
                                stream.accept_waveform(16000, samples[i:i + 1600])
                                while recognizer.is_ready(stream):
                                    recognizer.decode_stream(stream)
                            stream.accept_waveform(16000, np.zeros(16000, np.float32))
                            stream.input_finished()
                            while recognizer.is_ready(stream):
                                recognizer.decode_stream(stream)
                            text = recognizer.get_result(stream)
                        else:
                            stream.accept_waveform(16000, samples)
                            recognizer.decode_stream(stream)
                            text = stream.result.text
                        row = dict(id=case['id'], group=case['group'], expected=case['expected'],
                                   variant=variant['id'], mode=mode, bias=bias, text=text,
                                   durationSec=len(samples) / 16000, decodeMs=(time.perf_counter() - start) * 1000,
                                   sha256=hashlib.sha256(path.read_bytes()).hexdigest())
                        output.write(json.dumps(row, ensure_ascii=False) + '\n')
                        output.flush()
                        del stream
                print(variant['id'], mode, 'completed', len(cases) * 2, flush=True)
                del recognizer


if __name__ == '__main__':
    main()
