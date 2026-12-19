#!/usr/bin/env python3
"""Reconstruct the offline-signed APK using public signatures only."""
import base64
import hashlib
import io
import json
import struct
import subprocess
import sys
import zipfile
import zlib
from pathlib import Path

MAGIC = b'APK Sig Block 42'
V2_ID = 0x7109871a

def u32(n): return struct.pack('<I', n)
def u64(n): return struct.pack('<Q', n)
def lp(data): return u32(len(data)) + data
def sha256(data): return hashlib.sha256(data).digest()
def b64digest(data): return base64.b64encode(sha256(data))

def header(name, value):
    value = name.encode('ascii') + b': ' + value
    first, value = value[:70], value[70:]
    out = first + b'\r\n'
    while value:
        out += b' ' + value[:69] + b'\r\n'
        value = value[69:]
    return out

def v1_documents(apk):
    main = b'Manifest-Version: 1.0\r\nCreated-By: Hail offline release signing\r\n\r\n'
    sections = []
    with zipfile.ZipFile(io.BytesIO(apk)) as z:
        names = z.namelist()
        assert len(names) == len(set(names)), 'Duplicate ZIP entry'
        for entry in sorted(z.infolist(), key=lambda x: x.filename):
            if entry.is_dir():
                continue
            name = entry.filename
            up = name.upper()
            if up.startswith('META-INF/') and ('/' not in up[len('META-INF/'):]) and (up.endswith(('.SF', '.RSA', '.DSA', '.EC')) or up == 'META-INF/MANIFEST.MF' or up.startswith('META-INF/SIG-')):
                raise ValueError('Unexpected existing JAR signature')
            name_header = header('Name', name.encode('utf-8'))
            section = name_header + header('SHA-256-Digest', b64digest(z.read(entry))) + b'\r\n'
            sections.append((name_header, section))
    mf = main + b''.join(s for _, s in sections)
    sf = (b'Signature-Version: 1.0\r\nCreated-By: Hail offline release signing\r\nX-Android-APK-Signed: 2\r\n'
          + header('SHA-256-Digest-Manifest', b64digest(mf))
          + header('SHA-256-Digest-Manifest-Main-Attributes', b64digest(main)) + b'\r\n'
          + b''.join(n + header('SHA-256-Digest', b64digest(s)) + b'\r\n' for n, s in sections))
    return mf, sf

def split_zip(apk):
    off = apk.rfind(b'PK\x05\x06', max(0, len(apk)-65557))
    assert off >= 0 and off + 22 <= len(apk), 'Missing ZIP EOCD'
    sig, disk, cd_disk, n_disk, n, cd_size, cd_off, comment_len = struct.unpack_from('<4s4H2IH', apk, off)
    assert not disk and not cd_disk and n == n_disk and n < 65535
    assert cd_off + cd_size == off and off + 22 + comment_len == len(apk)
    return apk[:cd_off], apk[cd_off:off], apk[off:], n

def add_v1(apk, cms):
    mf, sf = v1_documents(apk)
    original, cd, eocd, n = split_zip(apk)
    payload = bytearray(original)
    cd = bytearray(cd)
    for name, data in [('META-INF/MANIFEST.MF', mf), ('META-INF/HAIL.SF', sf), ('META-INF/HAIL.RSA', cms)]:
        name = name.encode('ascii')
        offset = len(payload)
        pad = (-(offset + 30 + len(name))) % 4
        extra = struct.pack('<HH', 0xd935, pad) + b'\x00' * pad if pad else b''
        crc = zlib.crc32(data) & 0xffffffff
        dosdate = ((2026-1980)<<9) | (11<<5) | 30
        payload += struct.pack('<4s5H3I2H', b'PK\x03\x04', 20, 0, 0, 0, dosdate, crc, len(data), len(data), len(name), len(extra)) + name + extra + data
        cd += struct.pack('<4s6H3I5H2I', b'PK\x01\x02', 20, 20, 0, 0, 0, dosdate, crc, len(data), len(data), len(name), 0, 0, 0, 0, 0, offset) + name
    tail = bytearray(eocd)
    struct.pack_into('<HHII', tail, 8, n+3, n+3, len(cd), len(payload))
    return bytes(payload) + bytes(cd) + bytes(tail)

def v2_digest(v1_apk):
    original, cd, eocd, _ = split_zip(v1_apk)
    chunks = []
    for region in (original, cd, eocd):
        for start in range(0, len(region), 1048576):
            chunk = region[start:start+1048576]
            chunks.append(sha256(b'\xa5' + u32(len(chunk)) + chunk))
    return sha256(b'\x5a' + u32(len(chunks)) + b''.join(chunks))

def add_v2(apk, block):
    original, cd, eocd, _ = split_zip(apk)
    assert block[-16:] == MAGIC and struct.unpack_from('<Q', block)[0] == len(block)-8
    tail = bytearray(eocd)
    struct.pack_into('<I', tail, 16, len(original) + len(block))
    return original + block + cd + bytes(tail)

def assemble(unsigned, recipe):
    assert hashlib.sha256(unsigned).hexdigest() == recipe['unsigned_sha256'], 'Wrong unsigned APK'
    cms = base64.b64decode(recipe['v1_cms'], validate=True)
    signature = base64.b64decode(recipe['v2_signature'], validate=True)
    assert len(signature) == 512
    def openssl(args, data):
        return subprocess.run(['openssl', *args], input=data, stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True).stdout
    pem = openssl(['pkcs7', '-inform', 'DER', '-print_certs'], cms)
    cert = openssl(['x509', '-outform', 'DER'], pem)
    assert hashlib.sha256(cert).hexdigest() == '7a540f2191e3ab467986e728bb280323a1e549ec55f163dd6b81259572fc310e'
    pub = openssl(['pkey', '-pubin', '-outform', 'DER'], openssl(['x509', '-inform', 'DER', '-pubkey', '-noout'], cert))
    v1 = add_v1(unsigned, cms)
    alg = u32(0x0103)
    signed_data = lp(lp(alg + lp(v2_digest(v1)))) + lp(lp(cert)) + lp(b'')
    signer = lp(signed_data) + lp(lp(alg + lp(signature))) + lp(pub)
    value = lp(lp(signer))
    pair = u64(4 + len(value)) + u32(V2_ID) + value
    padlen = (-(8 + len(pair) + 8 + 16)) % 4096
    if padlen and padlen < 12:
        padlen += 4096
    if padlen:
        pair += u64(padlen - 8) + u32(0x42726577) + b'\x00' * (padlen - 12)
    size = len(pair) + 24
    block = u64(size) + pair + u64(size) + MAGIC
    signed = add_v2(v1, block)
    assert hashlib.sha256(signed).hexdigest() == recipe['signed_sha256'], 'Reconstructed APK hash mismatch'
    with zipfile.ZipFile(io.BytesIO(unsigned)) as a, zipfile.ZipFile(io.BytesIO(signed)) as b:
        assert b.testzip() is None
        assert set(b.namelist()) - set(a.namelist()) == {'META-INF/MANIFEST.MF', 'META-INF/HAIL.SF', 'META-INF/HAIL.RSA'}
        assert all(a.read(x) == b.read(x) and a.getinfo(x).header_offset == b.getinfo(x).header_offset for x in a.namelist())
    return signed

if __name__ == '__main__':
    Path(sys.argv[3]).write_bytes(assemble(Path(sys.argv[1]).read_bytes(), json.loads(Path(sys.argv[2]).read_text())))
