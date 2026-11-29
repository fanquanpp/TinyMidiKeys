# -*- coding: utf-8 -*-
"""
电脑端 MIDI 输入监听器(Windows winmm)。
用法: python midi_listen.py [秒数,默认30]
列出所有 MIDI 输入设备,打开第一个非空设备,实时打印收到的 MIDI 消息。
用于端到端验证:手机(USB MIDI 模式) → 电脑。
"""
import ctypes
import sys
import time
from ctypes import wintypes

winmm = ctypes.WinDLL("winmm", use_last_error=True)

MAXPNAMELEN = 32
MIM_DATA = 0x3C3
MIM_OPEN = 0x3C1
MIM_CLOSE = 0x3C2
MIM_LONGDATA = 0x3C4
CALLBACK_FUNCTION = 0x30000


class MIDIINCAPSW(ctypes.Structure):
    _fields_ = [
        ("wMid", wintypes.WORD),
        ("wPid", wintypes.WORD),
        ("vDriverVersion", wintypes.DWORD),
        ("szPname", wintypes.WCHAR * MAXPNAMELEN),
        ("dwFormats", wintypes.DWORD),
        ("wChannels", wintypes.WORD),
        ("wReserved", wintypes.WORD),
    ]


MidiInProc = ctypes.WINFUNCTYPE(
    None, ctypes.c_void_p, wintypes.UINT, wintypes.DWORD, wintypes.DWORD, wintypes.DWORD
)

# 声明 64 位参数类型,避免回调指针溢出
winmm.midiInOpen.argtypes = [
    ctypes.POINTER(ctypes.c_void_p), wintypes.UINT, ctypes.c_size_t, ctypes.c_size_t, wintypes.DWORD
]
winmm.midiInOpen.restype = ctypes.c_uint  # MMRESULT = UINT
winmm.midiInGetNumDevs.argtypes = []
winmm.midiInGetNumDevs.restype = wintypes.UINT
winmm.midiInGetDevCapsW.argtypes = [wintypes.UINT, ctypes.POINTER(MIDIINCAPSW), wintypes.UINT]
winmm.midiInGetDevCapsW.restype = ctypes.c_uint

messages = []


def callback(h, msg, instance, p1, p2):
    if msg == MIM_DATA:
        status = p1 & 0xFF
        d1 = (p1 >> 8) & 0xFF
        d2 = (p1 >> 16) & 0xFF
        kind = "NoteOn" if (status & 0xF0) == 0x90 and d2 > 0 else (
            "NoteOff" if (status & 0xF0) in (0x80, 0x90) else (
                "CC" if (status & 0xF0) == 0xB0 else hex(status)
            )
        )
        messages.append((time.time(), kind, status & 0x0F, d1, d2))
        print(f"[{time.strftime('%H:%M:%S')}] {kind} ch={(status & 0x0F) + 1} d1={d1} d2={d2}", flush=True)


def main():
    duration = int(sys.argv[1]) if len(sys.argv) > 1 else 30
    n = winmm.midiInGetNumDevs()
    print(f"MIDI 输入设备数量: {n}", flush=True)
    if n == 0:
        print("未发现任何 MIDI 输入设备 —— 手机端可能还没切到 MIDI 模式", flush=True)
        return 1

    caps = MIDIINCAPSW()
    chosen = None
    for i in range(n):
        winmm.midiInGetDevCapsW(i, ctypes.byref(caps), ctypes.sizeof(caps))
        print(f"  [{i}] {caps.szPname}", flush=True)
        if chosen is None:
            chosen = i

    if chosen is None:
        return 1

    cb = MidiInProc(callback)
    handle = ctypes.c_void_p()
    rc = winmm.midiInOpen(
        ctypes.byref(handle), chosen,
        ctypes.cast(cb, ctypes.c_void_p).value or 0, 0, CALLBACK_FUNCTION
    )
    if rc != 0:
        print(f"midiInOpen 失败 rc={rc}", flush=True)
        return 1
    winmm.midiInStart(handle)
    print(f">>> 监听设备 [{chosen}],{duration} 秒。请在手机上按琴键! <<<", flush=True)
    t0 = time.time()
    try:
        while time.time() - t0 < duration:
            time.sleep(0.2)
    finally:
        winmm.midiInStop(handle)
        winmm.midiInClose(handle)
        print(f"=== 结束:共收到 {len(messages)} 条消息 ===", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
