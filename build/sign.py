#!/usr/bin/env python3
"""Zip-align + APK Signature Scheme v2 signer (RSA-PKCS1v15-SHA256)."""
import struct, sys, os, zipfile, zlib, hashlib, datetime
from cryptography import x509
from cryptography.x509.oid import NameOID
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa, padding


def load_or_make_key(path):
    if os.path.exists(path + ".key.pem"):
        key = serialization.load_pem_private_key(open(path + ".key.pem", "rb").read(), None)
        cert = x509.load_pem_x509_certificate(open(path + ".cert.pem", "rb").read())
        return key, cert
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "UltraZoom SR")])
    cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
            .serial_number(x509.random_serial_number())
            .not_valid_before(datetime.datetime(2026, 1, 1))
            .not_valid_after(datetime.datetime(2056, 1, 1)).sign(key, hashes.SHA256()))
    open(path + ".key.pem", "wb").write(key.private_bytes(serialization.Encoding.PEM,
         serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
    open(path + ".cert.pem", "wb").write(cert.public_bytes(serialization.Encoding.PEM))
    return key, cert


def build_zip(files, out):
    """files: list of (arcname, bytes, store). Writes aligned zip without data descriptors."""
    cd = b""
    with open(out, "wb") as f:
        for name, data, store in files:
            nb = name.encode()
            crc = zlib.crc32(data) & 0xFFFFFFFF
            if store:
                comp, method = data, 0
            else:
                c = zlib.compressobj(9, zlib.DEFLATED, -15)
                comp, method = c.compress(data) + c.flush(), 8
            off = f.tell()
            extra = b""
            if store:
                align = 4096 if name.endswith(".so") else 4
                pad = (-(off + 30 + len(nb))) % align
                extra = b"\0" * pad
            f.write(struct.pack("<IHHHHHIIIHH", 0x04034B50, 20, 0, method, 0, 0x21, crc, len(comp), len(data),
                                len(nb), len(extra)) + nb + extra + comp)
            cd += struct.pack("<IHHHHHHIIIHHHHHII", 0x02014B50, 20, 20, 0, method, 0, 0x21, crc, len(comp),
                              len(data), len(nb), 0, 0, 0, 0, 0, off) + nb
        cdoff = f.tell()
        f.write(cd)
        f.write(struct.pack("<IHHHHIIH", 0x06054B50, 0, 0, len(files), len(files), len(cd), cdoff, 0))


def lp(b):
    return struct.pack("<I", len(b)) + b


def digest_sections(sections):
    chunks = []
    for s in sections:
        for i in range(0, len(s), 1 << 20):
            c = s[i:i + (1 << 20)]
            chunks.append(hashlib.sha256(b"\xa5" + struct.pack("<I", len(c)) + c).digest())
    return hashlib.sha256(b"\x5a" + struct.pack("<I", len(chunks)) + b"".join(chunks)).digest()


def sign_v2(apk_in, apk_out, key, cert):
    d = open(apk_in, "rb").read()
    eocd_off = d.rfind(b"PK\x05\x06")
    cd_size, cd_off = struct.unpack_from("<II", d, eocd_off + 12)
    s1, s3, s4 = d[:cd_off], d[cd_off:cd_off + cd_size], d[eocd_off:]
    top = digest_sections([s1, s3, s4])
    ALG = 0x0103
    digests = lp(struct.pack("<I", ALG) + lp(top))
    certs = lp(cert.public_bytes(serialization.Encoding.DER))
    signed = lp(digests) + lp(certs) + lp(b"")
    sig = key.sign(signed, padding.PKCS1v15(), hashes.SHA256())
    sigs = lp(struct.pack("<I", ALG) + lp(sig))
    pub = key.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    signer = lp(signed) + lp(sigs) + lp(pub)
    v2 = lp(lp(signer))
    pair = struct.pack("<QI", len(v2) + 4, 0x7109871A) + v2
    size = len(pair) + 8 + 16
    block = struct.pack("<Q", size) + pair + struct.pack("<Q", size) + b"APK Sig Block 42"
    s4n = bytearray(s4)
    struct.pack_into("<I", s4n, 16, cd_off + len(block))
    open(apk_out, "wb").write(s1 + block + s3 + bytes(s4n))


if __name__ == "__main__":
    stage, out, keybase = sys.argv[1], sys.argv[2], sys.argv[3]
    files = []
    for root, _, fs in os.walk(stage):
        for fn in sorted(fs):
            p = os.path.join(root, fn)
            arc = os.path.relpath(p, stage).replace(os.sep, "/")
            store = arc.endswith((".arsc", ".png"))   # native libraries are compressed and unpacked by the installer
            files.append((arc, open(p, "rb").read(), store))
    files.sort(key=lambda t: (t[0] != "AndroidManifest.xml", t[0]))
    build_zip(files, out + ".unsigned")
    key, cert = load_or_make_key(keybase)
    sign_v2(out + ".unsigned", out, key, cert)
    os.remove(out + ".unsigned")
    print("signed", out, os.path.getsize(out))
