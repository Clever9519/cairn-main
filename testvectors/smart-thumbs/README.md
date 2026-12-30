# What the owner chose to show for a person or a category (format v2, §27.8 field 5, §27.9 field 6; added 2026-12-28)

`manifest-thumbs.bin`, 637 bytes, SHA-256 `53daf65067234c3cba9eeed6cf7a01dfe030202c164e1d452c63fa62f1c1f7a5`: a plain
Manifest (sealed as §8 says on a phone and in a backup), generation 9, schema 9. Every id is 16 bytes counting up from the
first one given.

- Two `image/jpeg` photos of 4000 × 3000: P1 (id 0x10, thumb 0x20), P2 (id 0x30, thumb 0x40); one `video/mp4` of
  1920 × 1080, 12 seconds: V (id 0x50, thumb 0x60).
- `smart` with one image-vector shard (id 0x70, thumb 0x80, kind 2, photo search's model id) and one face shard (id 0x90,
  thumb 0xa0, kind 5, model id `yunet2023mar-auraface1-fp16-r1`), each part 0 with three items; `photo_search_on` and
  `faces_on` true, `categories_chosen` true.
- Categories: "Pets" (dog, cat) with `added` V and `thumb` V; "Boats" (boat) with `thumb` P1 and nothing else by hand;
  "Snow" with neither.
- People: "Grace" with anchor P1 face 0, `also` P2 and `thumb` P1; "Ada" with no anchor, `also` V and `thumb` V; "Mary" with
  anchor P2 face 1 and no `thumb`.

Checked by `SmartThumbsVectorTest`, which writes it with `VAULT_REGENERATE_VECTORS=1`. No other vector changed.
