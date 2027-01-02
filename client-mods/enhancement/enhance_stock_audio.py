"""Mix the original client's nonmusical enchantment and crafting cues for the altar."""
from contextlib import ExitStack
from io import BytesIO
import os
from pathlib import Path
import shutil
import subprocess
import sys
import wave

import numpy as np


RATE = 48000
UI = 'Sounds/UI/UI.pak'
EFFECT = 'Sounds/effect/effect.pak'
INPUTS = (UI, EFFECT)
# (filename, start time within the cue, maximum clip duration, mix gain)
CUES = {
    'charge': (2.40, .78, [
        ('stigma_equip_a.ogg', 0.00, .39, .87),
        ('alert_charge_a.ogg', 0.14, 2.26, .48),
        ('enchant_effect_01.ogg', 1.34, 1.06, .66),
    ]),
    'press': (.35, .63, [('stigma_equip_a.ogg', 0.0, .35, 1.0)]),
    'ok': (1.30, .71, [('craft_end_a.ogg', 0.0, 1.30, 1.0)]),
    'fail': (1.08, .60, [('enchant_effect_02.ogg', 0.0, 1.08, 1.0)]),
    'ward': (1.26, .64, [
        ('stigma_equip_a.ogg', 0.0, .25, .65),
        ('enchant_effect_03.ogg', .08, 1.18, 1.0),
    ]),
}


def decode(ffmpeg, archive, name):
    command = [ffmpeg, '-nostdin', '-v', 'error', '-i', 'pipe:0', '-vn',
               '-ac', '1', '-ar', str(RATE), '-f', 'f32le', 'pipe:1']
    raw = subprocess.run(command, input=archive.read(name), capture_output=True, check=True).stdout
    samples = np.frombuffer(raw, '<f4').copy()
    if not len(samples) or not np.isfinite(samples).all():
        raise ValueError(f'Could not decode local client sound {name}')
    return samples * (.82 / max(.82, np.max(np.abs(samples))))


def make_wave(samples, target_peak):
    # Peak match separate outcomes without clipping, and retain their natural decay.
    samples *= target_peak / max(.01, np.max(np.abs(samples)))
    with BytesIO() as output:
        with wave.open(output, 'wb') as sound:
            sound.setparams((1, 2, RATE, 0, 'NONE', 'not compressed'))
            sound.writeframes((samples * 32767).astype('<i2').tobytes())
        return output.getvalue()


def build_audio(client):
    ffmpeg = os.environ.get('AION_ENHANCE_FFMPEG') or shutil.which('ffmpeg')
    if not ffmpeg:
        raise ValueError('Set AION_ENHANCE_FFMPEG to the local FFmpeg executable for Enhancement audio.')
    sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'expanded-warehouse'))
    from codec import read_pak
    with ExitStack() as stack:
        archives = {key: stack.enter_context(read_pak(client / key)) for key in INPUTS}
        pcm = {}
        for _, _, tracks in CUES.values():
            for name, _, _, _ in tracks:
                if name not in pcm:
                    source = archives[EFFECT if name.startswith('enchant_effect_') else UI]
                    pcm[name] = decode(ffmpeg, source, name)
    assets = {}
    for cue, (length, peak, tracks) in CUES.items():
        mixed = np.zeros(round(length * RATE), dtype=np.float32)
        for name, start, duration, gain in tracks:
            offset = round(start * RATE)
            part = pcm[name][:min(round(duration * RATE), len(mixed)-offset)].copy()
            ramp_in = min(len(part) // 2, round(.004 * RATE))
            ramp_out = min(len(part) // 2, round(.13 * RATE))
            part[:ramp_in] *= np.linspace(0, 1, ramp_in)
            part[-ramp_out:] *= np.linspace(1, 0, ramp_out)
            mixed[offset:offset+len(part)] += part * gain
        assets[f'Sounds/UI/AetherfallEnhance/{cue}.wav'] = make_wave(mixed, peak)
    return assets
