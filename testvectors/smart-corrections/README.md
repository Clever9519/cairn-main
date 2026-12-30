# What the owner corrected by hand (format v2, §27.8 fields 3 and 4, §27.9 fields 4 and 5; added 2026-12-26)

`manifest-corrected.bin`, 583 bytes, SHA-256 `11696fb9add87aeb7b67f45706aed3a3b3124183fb8a847e5f5093abb090cb03`: a plain
Manifest (sealed as §8 says on a phone and in a backup), generation 8, schema 9. Every id is 16 bytes counting up from the
first one given.

- Three `image/jpeg` photos of 4000 × 3000: P1 (id 0x10, thumb 0x20), P2 (id 0x30, thumb 0x40), P3 (id 0x50, thumb 0x60).
- `smart` with one image-vector shard (id 0x70, thumb 0x80, kind 2, photo search's model id) and one face shard (id 0x90,
  thumb 0xa0, kind 5, model id `yunet2023mar-auraface1-fp16-r1`), each part 0 with three items; `photo_search_on` and
  `faces_on` true, `categories_chosen` true.
- Categories: "Pets" (dog, cat) with `added` P3 then P1, and `removed` P2; "Boats" (boat) with neither.
- People: "Grace" with anchor P1 face 0, `not_faces` P2 face 1, and `also` P3; "Ada" with no anchor and `also` P2.

Checked by `SmartCorrectionsVectorTest`, which writes it with `VAULT_REGENERATE_VECTORS=1`. No other vector changed.
