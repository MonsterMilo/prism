#!/usr/bin/env python3
"""A made-up Bed Wars fight for the e2e test: Cheater blocks with the sword right after every one
of 11 hits (Auto Block-Hit), and so does Mate, who is on your team (never flagged).
usage: anticheat-fight.py            -> lines for the fake game's "packets" flag
       anticheat-fight.py <x.mcpr>   -> the same fight as a recording, for the bench"""
import json, struct, sys, zipfile

def varint(v):
    out = b''
    while True:
        b = v & 0x7f; v >>= 7
        if v: out += bytes([b | 0x80])
        else: return out + bytes([b])
def s(x): b = x.encode(); return varint(len(b)) + b

GAP = 60   # ms between hits
players = [(10, 'Cheater', 0xa), (11, 'Victim', 0xb), (12, 'Mate', 0xc), (13, 'Target', 0xd)]
uuid = lambda n: struct.pack('>QQ', 0x0123456789ab4def, 0x8000000000000000 | n)

def fight():
    """(ms, name, id, body) in order."""
    out = []
    add = lambda t, name, pid, body: out.append((t, name, pid, body))
    info = varint(0) + varint(len(players))
    for _, name, n in players: info += uuid(n) + s(name) + varint(0) + varint(0) + varint(20) + b'\x00'
    add(0, 'S38PacketPlayerListItem', 0x38, info)
    team = lambda name, prefix, members: s(name) + b'\x00' + s(name) + s(prefix) + s('') + b'\x01' + s('always') + b'\x0c' + varint(len(members)) + b''.join(s(m) for m in members)
    add(0, 'S3EPacketTeams', 0x3E, team('Red', '§cR ', ['Tester', 'Mate', 'Victim']))
    add(0, 'S3EPacketTeams', 0x3E, team('Blue', '§9B ', ['Cheater', 'Target']))
    for i, (eid, name, n) in enumerate(players):
        x = (i % 2) * 64   # 2 blocks apart (fixed point, 1/32)
        add(0, 'S0CPacketSpawnPlayer', 0x0C, varint(eid) + uuid(n) + struct.pack('>iiibbh', x, 64 * 32, (i // 2) * 64, 0, 0, 267) + b'\x00\x00\x7f')
    meta = lambda eid, f: varint(eid) + b'\x00' + bytes([f]) + b'\x7f'
    for k in range(11):
        t = 200 + k * GAP
        for hitter, victim in ((10, 11), (12, 13)):
            add(t, 'S0BPacketAnimation', 0x0B, varint(hitter) + b'\x00')   # swing
            add(t, 'S0BPacketAnimation', 0x0B, varint(victim) + b'\x01')   # hurt
            add(t, 'S1CPacketEntityMetadata', 0x1C, meta(hitter, 0x10))     # blocks
            add(t, 'S1CPacketEntityMetadata', 0x1C, meta(hitter, 0x00))
    return out

if len(sys.argv) > 1:
    rec = b''
    rec_login = varint(0x01) + struct.pack('>iBbBB', 1, 0, 0, 0, 16) + s('default') + b'\x00'
    rec += struct.pack('>ii', 0, len(rec_login)) + rec_login
    for t, _, pid, body in fight():
        d = varint(pid) + body
        rec += struct.pack('>ii', t, len(d)) + d
    with zipfile.ZipFile(sys.argv[1], 'w') as z:
        z.writestr('metaData.json', json.dumps({'selfId': 1, 'duration': 2000}))
        z.writestr('recording.tmcpr', rec)
else:
    last = 0
    for t, name, _, body in fight():
        if t > last: print('wait', t - last); last = t
        print(name, body.hex())
