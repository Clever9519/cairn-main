# Whisper base.en (speech to text)

"Turn speech into text" ships OpenAI's Whisper base.en model, as the int8 ("quantized") ONNX export published by
onnx-community (`onnx-community/whisper-base.en`, revision 51eefc0af78b103839eda9e7e4f4186acc6517fe): the encoder
(`assets/smart/whisper_encoder.onnx`) and the merged decoder (`assets/smart/whisper_decoder.onnx`). Its token table
(`assets/smart/whisper_vocab.bin.gz`) is made from the same release's `tokenizer.json` and `generation_config.json`.
Whisper's code and model weights were released by OpenAI under the MIT License (https://github.com/openai/whisper).
The Hugging Face copy of the weights the export was made from (`openai/whisper-base.en`) is marked Apache-2.0 on its
model card.

## Whisper

```
MIT License

Copyright (c) 2022 OpenAI

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```
