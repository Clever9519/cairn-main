# Text data test vector (format v2, §27.2.1; added 2026-12-23 night, awaiting Owner's review)

`text-data.bin`, 70 bytes, SHA-256 `f1e45a646370b690a13069098e5340bc1f981438d66e58385b3de7069e24fe3a`: one picture's `data` in a
text shard (§27.1 kind 1), not sealed: it is what goes inside a shard's entry. Two lines, "BOARDING PASS" (corners 1000, 2000,
30000, 2000, 30000, 5000, 1000, 5000; confidence 97) and "Gate 14" (corners 1000, 6000, 12000, 6000, 12000, 8000, 1000, 8000;
confidence 88). Written by hand from §27.2.1 and checked by `TextDataVectorTest`. Run it with `VAULT_REGENERATE_VECTORS=1` to
rewrite it.

# Text reading's switch and a backup's smart index (§27.1 field 4, §27.7; added 2026-12-24 with Owner's yes)

`manifest-text-on.bin`, 167 bytes, SHA-256 `d808c5344c0707ad7436dd410c543b60c0aad9bd4ce7757c65a0d45380c735a3`: a plain
Manifest (on a phone and in a backup it is sealed as §8 says), `schema_version` 9, generation 5, one JPEG photo (id bytes
0x10..0x1f, thumb 0x20..0x2f, 2,400,000 bytes, 4000 × 3000), and `smart` with one text shard (id 0x30..0x3f, thumb
0x40..0x4f, kind 1, the app's text model id, part 0, one item) and `text_on` true (field 4). It is what a backup of an area
with text reading on keeps of the smart index. Checked by `SmartSwitchVectorTest`.

`words-record.bin`, 4,168 bytes, SHA-256 `d709983c423c4af389f3594034e03aed9d3d1fdfe056c590f6f286f03dc4c527`: a device's
`words` record (§26.4 kind 6, record_version 1, `n` 3, area 0) naming one text shard (kind 1, model
`pp-ocrv6-small-int8-r1`, part 0, two items, `container_size` 65,664) with `text_on`. VMK, vault_id, device and ids are
the first bytes of the deterministic stream seeded with `cairn/smart-text/words/v1/seed`, in that order, then the nonce.
Checked by `SyncWordsVectorTest`.

`colour-data.bin`, 12 bytes, SHA-256 `5cc4462ec03b7bdb18c007448ae06ef1cbb1bef348a651e65ebd94ff52ed02a5`: §27.2.2's `data`
for a 128 × 64 picture, left half blue (30, 80, 220), right half white (250, 250, 250): version 1, then blue 128 and white
128, every other share 0. Checked by `ColourDataVectorTest`.
