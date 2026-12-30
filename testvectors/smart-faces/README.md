# Face grouping fixtures and vectors (format v2, §27.2.5 and §27.9; added 2026-12-25)

`face-data.bin`, 1,052 bytes, SHA-256 `99a4a7dde1f1fec6ff63cc091bbe84da117647f911fe1ec861e763d3899b3aeb`: one photo's
`data` in a face shard (§27.2.5): two faces, largest first: box (1000, 2000, 30000, 36000), score 97, vector the unit
vector of sin(0.1 i); then (40000, 5000, 8000, 9000), score 91, vector of cos(0.37 i). Checked by `FaceDataVectorTest`.

`manifest-faces-on.bin`, 216 bytes, SHA-256 `cf218a72d7d63613309c9d7f9bd05b84a7f80e589731f6be7fecde796e3cb98f`: a plain
Manifest, generation 7, one `image/jpeg` photo (id 0x10..0x1f, thumb 0x20..0x2f, 4000 × 3000), and `smart` with one face
shard (id 0x30..0x3f, thumb 0x40..0x4f, kind 5, model id `yunet2023mar-auraface1-fp16-r1`, part 0, one item),
`faces_on` (field 10) true, and `people` (field 11): "Grace" with the photo's face 0, and an unnamed hidden person with
its face 1. Checked by `FaceDataVectorTest`.

References made with the real models by a script outside the repo (NumPy, ONNX Runtime 1.32 and, to check them,
OpenCV 5.1), from torchvision's test pictures:

- `yunet-raw.bin` (2,772 bytes, SHA-256 `bedabfb0f69bcfe9646e5dd7914b41548f3f54509824785b2587a5cba6cd441e`): YuNet's
  outputs for Grace Hopper (517 × 606) and FudanPed00054 (498 × 533), each letterboxed to 640 and rounded to whole
  numbers: u32 LE pictures; for each, u32 LE places, each u8 stride, u32 LE place, then 16 f32 LE (cls, obj, 4 bbox, 10
  kps), only places scoring 0.3 or more. `yunet-expected.txt` (SHA-256
  `8f1132d274d7d34e495cbea17c1c5eec169c6927fddcb2dcb57f6e15d6a91061`): the faces found at 0.6 and NMS 0.3, one per line
  (picture, score, x, y, w, h, ten points), the same as `cv2.FaceDetectorYN` gives. `FaceDetectTest`.
- `align.txt` (SHA-256 `daa0e29e08d28c02f44e79157c7aee1a4ab9fc1da1a1a252f04222501cffa44e`): Grace Hopper's five points
  in a 517 × 606 picture, then the six numbers of the transform onto ArcFace's template (Umeyama). `align-crop.bin`
  (37,632 bytes, SHA-256 `f40828d4190ca3b8f38e5c3cfbda16430edd25f6b4cb1cf9aca9a261e0d6ccbf`): the 112 × 112 RGB crop,
  rounded to bytes, of the made-up picture R = (7x + 3y) mod 256, G = (x²/7 + 5y) mod 256, B = (xy/11) mod 256 under
  it; identical to `cv2.warpAffine`'s. `FaceAlignTest`.
- `real-faces.bin` (7,426 bytes, SHA-256 `6a0e6ed5638c71f6e640866018eb629db1f419d25de10d6acff64fa6a202b5c2`): u32 LE
  pictures, then for each a u32 LE length and its §27.2.5 `data`: Grace Hopper as published, re-encoded, mirrored,
  cropped, darker, smaller, turned 12° and with more contrast; the astronaut and her mirror; person1 doubled; FudanPed
  tripled (three faces). `PeopleTest` groups them: the eight Grace Hoppers (cosines 0.89 to 0.98), the two astronauts,
  and nothing else; different people are −0.08 to 0.28 apart.
