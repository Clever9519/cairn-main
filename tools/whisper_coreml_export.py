# Makes iosApp/Cairn/Models/WhisperEncoder.mlpackage and WhisperDecoder.mlpackage from openai/whisper-base.en (the
# weights of the ONNX files Android uses). Run in a venv with torch, transformers and coremltools 9.
# Whisper base.en for Core ML: encoder (mel [1,80,3000] -> hidden [1,1500,512]) and a stateless decoder
# (tokens [1,N] int32, N 1..224, + hidden -> logits of the last position [1,51864]). fp16, int8 weights per channel.
import torch, numpy as np, coremltools as ct
from transformers import WhisperForConditionalGeneration
from coremltools.optimize.coreml import OpLinearQuantizerConfig, OptimizationConfig, linear_quantize_weights
m = WhisperForConditionalGeneration.from_pretrained('/home/claude/whisper/hf', attn_implementation='eager').eval()
class Enc(torch.nn.Module):
    def __init__(s, m): super().__init__(); s.e = m.model.encoder
    def forward(s, mel): return s.e(mel).last_hidden_state
N = 224
class Dec(torch.nn.Module):
    """224 token places, filled from the start and padded after; causal, so padding never changes an earlier place.
    Gives the logits at place [last] (int32 [1])."""
    def __init__(s, m):
        super().__init__(); s.d = m.model.decoder; s.p = m.proj_out
        s.register_buffer('mask', torch.triu(torch.full((N, N), -1e4), 1)[None, None])
    def forward(s, tokens, hidden, last):
        d = s.d
        x = d.embed_tokens(tokens.long()) + d.embed_positions.weight[:N][None]
        for layer in d.layers:
            out = layer(x, attention_mask=s.mask, encoder_hidden_states=hidden)
            x = out[0] if isinstance(out, tuple) else out
        x = d.layer_norm(x)
        row = torch.index_select(x[0], 0, last.long())
        return s.p(row)
mel = torch.zeros(1, 80, 3000)
with torch.no_grad():
    hid = Enc(m)(mel)
    tok = torch.zeros(1, N, dtype=torch.int32); tok[0, :2] = torch.tensor([50257, 50362])
    last = torch.tensor([1], dtype=torch.int32)
    ref = Dec(m)(tok, hid, last)
    # The same as the library's own decoder at that place.
    lib = m.proj_out(m.model.decoder(input_ids=tok[:, :2].long(), encoder_hidden_states=hid, use_cache=False).last_hidden_state[:, -1])
    print('max diff vs library decoder', float((ref - lib).abs().max()))
cfg = OptimizationConfig(global_config=OpLinearQuantizerConfig(mode='linear_symmetric', dtype='int8', granularity='per_channel'), op_type_configs={'gather': None})
ep = torch.export.export(Enc(m), (mel,)).run_decompositions({})
me = ct.convert(ep, convert_to='mlprogram', compute_precision=ct.precision.FLOAT16, minimum_deployment_target=ct.target.iOS17)
me = linear_quantize_weights(me, cfg)
ed = torch.export.export(Dec(m), (tok, hid, last)).run_decompositions({})
md = ct.convert(ed, convert_to='mlprogram', compute_precision=ct.precision.FLOAT16, minimum_deployment_target=ct.target.iOS17)
# The token table is shared with the output layer (tied weights), so both are quantized together.
cfg_d = OptimizationConfig(global_config=OpLinearQuantizerConfig(mode='linear_symmetric', dtype='int8', granularity='per_channel'))
md = linear_quantize_weights(md, cfg_d)
for mm, ins, outs, name in [(me, ['mel'], ['hidden'], 'WhisperEncoder'), (md, ['tokens', 'hidden', 'last'], ['logits'], 'WhisperDecoder')]:
    spec = mm._spec
    for old, new in zip([i.name for i in spec.description.input], ins): ct.utils.rename_feature(spec, old, new)
    for old, new in zip([o.name for o in spec.description.output], outs): ct.utils.rename_feature(spec, old, new)
    ct.models.MLModel(spec, weights_dir=mm.weights_dir, skip_model_load=True).save(f'/home/claude/coreml/{name}.mlpackage')
    s2 = ct.models.MLModel(f'/home/claude/coreml/{name}.mlpackage', skip_model_load=True).get_spec()
    print(name, [(i.name, list(i.type.multiArrayType.shape), i.type.multiArrayType.dataType) for i in s2.description.input], [o.name for o in s2.description.output])
