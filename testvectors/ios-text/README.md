# Text reading on iPhone: thirteen pictures and Android's words

For `TextReadingIosTest` (Core ML on the simulator). Each file in `pictures.txt` is made up (no real person, shop or
card); its `.txt` holds the lines, in order, that the shared `PageReader` gave for it with Android's own two files
(`text_det.onnx` d1de8192…, `text_rec.onnx` 63265309…) on ONNX Runtime 1.32, on a PC: 273 lines in all.

Three are large: `square-1.png` is a photo at the finder's largest size (1920 x 1920); `photo-1.jpg` is a camera's JPEG of
4000 x 3000 stored on its side (EXIF 6); `scan-1.pdf` is one scanned page without a text layer, turned by the PDF. Android's
words for the last two came from the picture as a PC shrinks or draws it. Three ways of shrinking, and two PDF
programs, gave the same words, so Apple's own should too.

**These are easy ones, and passing them does not show that the two phones always agree.** Ten were chosen among 87 pictures
(2,536 lines), the three large ones made later. On all thirteen, Android's files give the same words with ONNX Runtime's
optimising on and off, and the converted model, run on a PC, gives them too. Of the 87, 20 have a line that the converted
model reads otherwise, and 19 one that Android's own files read otherwise when run the other way; in lines, 2,469 and
2,472 the same, 55 and 45 different, 12 and 19 missing. None of those pictures is in this folder: they are the dense
pages, two pages with accents, one upside down, a dark one, very short words, and public samples (forms, Chinese, Korean).

**Why a line can differ.** Not only Core ML:
- Android rounds the numbers inside its network to 256 steps, chosen anew for each picture. The iPhone's network leaves
  that out and works in half precision with the same weights. Copying that rounding was tried and dropped: it did not make the
  words more alike.
- Apple's decoders and PDF drawing give slightly other pixels (the last two files only).

So a difference here is a reason to look, first at which of these it is. Never change a `.txt` to make the test pass.
