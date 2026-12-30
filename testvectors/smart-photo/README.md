# Photo search fixtures (format v2, §27.2.3; added 2026-12-24)

`tokens.txt`, `images.f32`, `background.f32`, `queries.f32`, `names.json`: tokens and vectors made by open_clip 4.3.0 with
TinyCLIP ViT-40M/32 for a few test pictures and words, so `PhotoSearchTest` can check the tokenizer and the matching
without loading the model. Written by a script outside the repo; they change only with the model.

# Photo search's stored data and the categories (§27.2.3, §27.8; added 2026-12-24 night)

`photo-vector.bin`, 517 bytes, SHA-256 `7ece8a6a5f8e818d0aa43cab5b6ae2353f3e92c00efcf03457d27f3b88d5aab7`: one photo's
`data` in an image-vector shard: version 1, the scale, then 512 signed bytes, for the unit vector whose component i is
(i mod 7) − 3 before scaling to length 1. Checked by `PhotoSearchVectorTest`.

`manifest-photo-search-on.bin`, 225 bytes, SHA-256 `6e492ab869bd89e540d52ce7d5c9cd91804b76254fc58239e50e946ff351a492`: a
plain Manifest (sealed as §8 says on a phone and in a backup), generation 6, one JPEG photo (ids as in
`smart-text/manifest-text-on.bin`), and `smart` with one image-vector shard (id 0x30..0x3f, thumb 0x40..0x4f, kind 2,
photo search's model id, part 0, one item), `photo_search_on` true, and two chosen categories: "People" (person, people,
selfie) and "Boats" (boat, ship). Checked by `PhotoSearchVectorTest`.

# Real photos for the matching (added 2026-12-26)

`coco-photos.bin`, 103,400 bytes, SHA-256 `8e6813d6a21d2942f17d25a347ef3803c4d8dbeaf4a13c977a0dbf5f610b1743`: 200
photos of COCO val2017 as a phone keeps them, 517 bytes each (§27.2.3), numbers only: made with `clip_image.onnx` of the
app's model list and `ClipImage`'s preparation, repeated in Python. `coco-queries.bin`, 10,340 bytes, SHA-256
`b215acbc589805d356b8487d8ad6d4b10486af17a21baeadd408d929f7a5ed55`: "a photo of <search>" for 20 searches,
each encoded by itself with `clip_text.onnx`, in the same 517-byte form. `coco-labels.txt`: the photos' COCO ids, then a
line for each search: which of the 200 are right, and which are not judged. Right: COCO marks the thing at 0.5 to 2% of the
picture or more, or two of its five captions name it. Not judged: smaller, or one caption. The last six searches have no
right photo. Up to six right photos for each search were picked first, the rest at random. No picture is here. COCO's
annotations: cocodataset.org, CC BY 4.0. Checked by `PhotoSearchTest`.
