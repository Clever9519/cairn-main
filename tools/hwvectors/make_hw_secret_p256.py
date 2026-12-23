#!/usr/bin/env python3
"""Makes testvectors/hw-secret-p256.json, the expected values of docs/VAULT_FORMAT.md section 25.1.

Test tooling only, never app code. Python standard library only: hashlib.blake2b and plain modular arithmetic
for P-256. The app does no curve maths (CLAUDE.md rule 1 on iPhone); CryptoKit does it on the phone. This program
exists so that the expected values come from somewhere other than the app (section 25.5).

    python -I tools/hwvectors/make_hw_secret_p256.py           writes the file
    python -I tools/hwvectors/make_hw_secret_p256.py --check   regenerates in memory and compares with the file

The private key below is a fixed test value. It is not, and must never become, a real key.
"""

import hashlib
import json
import os
import sys

# ---- P-256 (SEC 2 v2 section 2.4.2, FIPS 186-4 D.1.2.3), y^2 = x^3 - 3x + b over GF(p) ----------------------

P = 0xFFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF
A = P - 3
B = 0x5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B
N = 0xFFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551
GX = 0x6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296
GY = 0x4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5
G = (GX, GY)
INFINITY = None

# ---- Section 25.1 ---------------------------------------------------------------------------------------------

DOMAIN_INPUT = b"com.cairn.studio/hw-secret/v1"
DOMAIN_POINT = b"com.cairn.studio/hw-point-p256/v1"
DOMAIN_SECRET = b"com.cairn.studio/hw-secret-p256/v1"
CANDIDATES = 128

# The fixed test private key: BLAKE2b-256 of a label, checked to be in [1, n-1]. 32 bytes big-endian, as CryptoKit's
# P256.KeyAgreement.PrivateKey(rawRepresentation:) takes it.
D_LABEL = b"cairn test vector only: hw-secret-p256 private key d"

# How the inputs are chosen, so that the file is reproducible: seeds 0, 1, 2, ... give a vault_id and a
# pattern_key; the first FIRST_SEEDS seeds are taken whatever their j, then the first LATE_COUNT later seeds
# whose j >= LATE_J.
SEED_LABEL_VAULT_ID = b"cairn test vector only: vault_id"
SEED_LABEL_PATTERN_KEY = b"cairn test vector only: pattern_key"
FIRST_SEEDS = 4
LATE_J = 4
LATE_COUNT = 3

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.normpath(os.path.join(HERE, "..", "..", "testvectors", "hw-secret-p256.json"))


def on_curve(pt):
    if pt is INFINITY:
        return True
    x, y = pt
    return 0 <= x < P and 0 <= y < P and (y * y - (x * x * x + A * x + B)) % P == 0


def add(p1, p2):
    if p1 is INFINITY:
        return p2
    if p2 is INFINITY:
        return p1
    x1, y1 = p1
    x2, y2 = p2
    if x1 == x2 and (y1 + y2) % P == 0:
        return INFINITY
    if p1 == p2:
        lam = (3 * x1 * x1 + A) * pow(2 * y1, -1, P) % P
    else:
        lam = (y2 - y1) * pow(x2 - x1, -1, P) % P
    x3 = (lam * lam - x1 - x2) % P
    return (x3, (lam * (x1 - x3) - y1) % P)


def mul(k, pt):
    result = INFINITY
    addend = pt
    while k:
        if k & 1:
            result = add(result, addend)
        addend = add(addend, addend)
        k >>= 1
    return result


def decompress(c, odd):
    """The point (c, y) with y's parity as given, or None when 0x02/0x03 || c is not a valid compressed point."""
    if c >= P:
        return None
    rhs = (c * c * c + A * c + B) % P
    y = pow(rhs, (P + 1) // 4, P)  # p = 3 mod 4
    if y * y % P != rhs:
        return None
    if (y & 1) != odd:
        y = (P - y) % P
    return (c, y)


def b2b256(message, key=b""):
    return hashlib.blake2b(message, digest_size=32, key=key).digest()


def be32(v):
    return v.to_bytes(32, "big")


def self_test():
    assert P == 2**256 - 2**224 + 2**192 + 2**96 - 1, "p is not the P-256 prime"
    assert P % 4 == 3, "the square root needs p = 3 mod 4"
    assert on_curve(G), "G is not on the curve"
    assert mul(N, G) is INFINITY, "n * G is not the point at infinity"
    assert mul(N - 1, G) == (GX, P - GY), "(n - 1) * G is not -G"
    # RFC 6979 A.2.5, the P-256 key pair: a published private key and its public key.
    x = 0xC9AFA9D845BA75166B5C215767B1D6934E50C3DB36E89B127B8A622B120F6721
    ux = 0x60FED4BA255A9D31C961EB74C6356D68C049B8923B61FA6CE669622E60F29FB6
    uy = 0x7903FE1008B8BC99A41AE9E95628BC64F2F1B20C2D7E9F5177A3C294D4462299
    assert mul(x, G) == (ux, uy), "the RFC 6979 public key does not match"
    assert decompress(GX, GY & 1) == G, "decompressing G gives another point"
    # Diffie-Hellman agrees both ways.
    k1, k2 = 0x1234567, 0x89ABCDEF
    assert mul(k1, mul(k2, G)) == mul(k2, mul(k1, G))
    assert len(DOMAIN_INPUT) == 29 and len(DOMAIN_POINT) == 33 and len(DOMAIN_SECRET) == 34


def private_key():
    d = int.from_bytes(b2b256(D_LABEL), "big")
    assert 1 <= d < N, "the label gives a private key outside [1, n-1]; choose another label"
    return d


def seed_input(seed):
    s = seed.to_bytes(4, "big")
    vault_id = hashlib.blake2b(SEED_LABEL_VAULT_ID + s, digest_size=16).digest()
    pattern_key = b2b256(SEED_LABEL_PATTERN_KEY + s)
    return vault_id, pattern_key, DOMAIN_INPUT + vault_id + pattern_key


def candidates(inp):
    return [b2b256(DOMAIN_POINT + bytes([i]) + inp) for i in range(CANDIDATES)]


def make_case(seed, d):
    vault_id, pattern_key, inp = seed_input(seed)
    assert len(inp) == 77
    cs = candidates(inp)
    j = None
    for i, c in enumerate(cs):
        if decompress(int.from_bytes(c, "big"), 0) is not None:
            j = i
            break
    assert j is not None, "no valid candidate in 128 (chance about 2^-128)"
    point = decompress(int.from_bytes(cs[j], "big"), 0)
    assert on_curve(point) and point[1] % 2 == 0
    shared = mul(d, point)
    assert shared is not INFINITY
    z = be32(shared[0])
    hw = b2b256(DOMAIN_SECRET + cs[j] + inp, key=z)
    return {
        "seed": seed,
        "vault_id": vault_id.hex(),
        "pattern_key": pattern_key.hex(),
        "input": inp.hex(),
        "j": j,
        "candidates": [
            {"i": i, "c": cs[i].hex(), "valid": i == j} for i in range(j + 1)
        ],
        "c_127": cs[CANDIDATES - 1].hex(),
        "c_j": cs[j].hex(),
        "z": z.hex(),
        "hardware_secret": hw.hex(),
    }


def mirror(case, d):
    c = int.from_bytes(bytes.fromhex(case["c_j"]), "big")
    even = decompress(c, 0)
    odd = decompress(c, 1)
    assert odd is not None and odd[1] % 2 == 1 and add(even, odd) is INFINITY
    z = be32(mul(d, odd)[0])
    assert z.hex() == case["z"], "the mirror point gives another Z"
    return {
        "seed": case["seed"],
        "compressed_02": "02" + case["c_j"],
        "compressed_03": "03" + case["c_j"],
        "z": z.hex(),
    }


def generate():
    self_test()
    d = private_key()
    cases = [make_case(s, d) for s in range(FIRST_SEEDS)]
    seed = FIRST_SEEDS
    late = 0
    while late < LATE_COUNT:
        case = make_case(seed, d)
        if case["j"] >= LATE_J:
            cases.append(case)
            late += 1
        seed += 1
    return {
        "about": "docs/VAULT_FORMAT.md section 25.1, made by tools/hwvectors/make_hw_secret_p256.py. "
                 "Test values only. c_i = BLAKE2b-256(point_domain || u8(i) || input); j = the lowest i for which "
                 "0x02 || c_i is a valid compressed P-256 point; z = x of d * P, big-endian; hardware_secret = "
                 "BLAKE2b-256(key = z, message = secret_domain || c_j || input). Each case lists every c_i up to j.",
        "curve": "P-256",
        "private_key_d": be32(d).hex(),
        "input_domain": DOMAIN_INPUT.decode(),
        "point_domain": DOMAIN_POINT.decode(),
        "secret_domain": DOMAIN_SECRET.decode(),
        "candidate_count": CANDIDATES,
        "cases": cases,
        "mirror": mirror(cases[-1], d),
    }


def render(doc):
    return json.dumps(doc, indent=2) + "\n"


def main(argv):
    doc = generate()
    if argv[1:] == ["--check"]:
        with open(OUT, "r", encoding="utf-8") as f:
            committed = json.load(f)
        if committed != doc:
            print("MISMATCH: " + OUT + " differs from what this program makes")
            return 1
        print("OK: " + OUT + " matches (" + ", ".join("j=%d" % c["j"] for c in doc["cases"]) + ")")
        return 0
    if argv[1:]:
        print(__doc__)
        return 2
    with open(OUT, "w", encoding="utf-8", newline="\n") as f:
        f.write(render(doc))
    print("wrote " + OUT + " (" + ", ".join("j=%d" % c["j"] for c in doc["cases"]) + ")")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
