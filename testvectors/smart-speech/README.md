# Speech to text fixtures and vectors (format v2, §27.2.4; added 2026-12-25)

`transcript-data.bin`, 70 bytes, SHA-256 `bef4024cda2f3a8f58a30c5665c01a450adb35102582fd93e5dadae75631407a`: one
recording's `data` in a transcript shard (§27.2.4): "Remember to call the bank." from 0 to 30,000 ms, then "Café at 2,30
on Friday." from 30,000 to 41,250 ms. Checked by `TranscriptVectorTest`.

`manifest-speech-on.bin`, 149 bytes, SHA-256 `d6554c90c9fb797202fe1d2ac3914ec96bece0efd12471931e8b9d1bfed14dfe`: a plain
Manifest (sealed as §8 says on a phone and in a backup), generation 7, one `audio/aac` recording of 41,250 ms (ids as in
`smart-text/manifest-text-on.bin`), and `smart` with one transcript shard (id 0x30..0x3f, thumb 0x40..0x4f, kind 4,
model id `whisper-base.en-int8-r1`, part 0, one item) and `speech_on` (field 9) true. Checked by `TranscriptVectorTest`.

`mel-frames.f32` (SHA-256 `733a19870dff9b28c1080d0c7c616df0c963c4632105a9f09c4910701e877eef`) and `tokens.txt` (SHA-256
`b934b01b34f81f001a9bd46db8a36629ec7927aa945128b4149f7e2647ca6a92`): references from Hugging Face transformers'
`WhisperFeatureExtractor` and `WhisperTokenizer` with base.en's configuration, made by a script outside the repo.
`mel-frames.f32` is frames 0, 1, 2, 3, 50, 100, 155, 200, 249, 250, 251, 260, 1000 and 2999 (80 little-endian floats each)
of the features of 2.5 s of a 440 Hz tone, a rising 1,234.5 Hz tone and noise from a fixed generator (`WhisperMelTest`
makes the same sound). `tokens.txt` is three lines of token ids and the text they write (`SpeechTest`).
