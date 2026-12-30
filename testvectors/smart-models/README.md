# Two small model files, kept for tests (2026-12-25)

Since 2026-12-25 the Smart features' models are downloaded when the owner turns a feature on
(`shared/src/commonMain/kotlin/com/cairnlabs/core/smart/ModelList.kt`), and none is in the app. These two small files,
byte for byte the hosted ones, stay here so the tokenizer tests run everywhere (they are not in the app):

- `clip_bpe.txt.gz`, 1,356,917 bytes, SHA-256 `924691ac288e54409236115652ad4aa250f48203de50a9e4722a6ecd48d6804a`: photo search's merges (`PhotoSearchTest`).
- `whisper_vocab.bin.gz`, 212,494 bytes, SHA-256 `14ac98fcf170405cd1c3e82b6729bd103bd7d21ddb2ffed7c2a6af9a0c533b55`: speech to text's token bytes (`SpeechTest`).

`ModelListTest` checks both against `ModelList`, and every other listed file against the copy kept for hosting when
this computer has it.
