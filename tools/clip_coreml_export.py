# Makes iosApp/Cairn/Models/ClipImage.mlpackage and ClipText.mlpackage from TinyCLIP 40M (the same weights as
# Android's clip_*.onnx), fp16 with per-channel int8 weights (the text embedding kept fp16: 224 of its rows are zero).
# Run with torch, open_clip and coremltools 9 in a venv of its own; model.pt is the state dict saved by the ONNX export.
import torch, open_clip, coremltools as ct, numpy as np, sys
from open_clip.model import CLIP, CLIPVisionCfg, CLIPTextCfg
model = CLIP(embed_dim=512, vision_cfg=CLIPVisionCfg(image_size=224, layers=12, width=512, patch_size=32, head_width=64),
             text_cfg=CLIPTextCfg(context_length=77, vocab_size=49408, width=512, heads=8, layers=6))
model.load_state_dict(torch.load('/home/claude/clipwork/model.pt', map_location='cpu'))
model.eval()
class Img(torch.nn.Module):
    def __init__(s, m): super().__init__(); s.m = m
    def forward(s, x): return torch.nn.functional.normalize(s.m.encode_image(x), dim=-1)
class Txt(torch.nn.Module):
    def __init__(s, m): super().__init__(); s.m = m
    def forward(s, t): return torch.nn.functional.normalize(s.m.encode_text(t), dim=-1)
img = torch.export.export(Img(model), (torch.randn(1, 3, 224, 224),)).run_decompositions({})
mi = ct.convert(img, inputs=None,
                convert_to='mlprogram', compute_precision=ct.precision.FLOAT16, minimum_deployment_target=ct.target.iOS17)
tok = open_clip.get_tokenizer('ViT-B-32')(['a photo of a dog'])
txt = torch.export.export(Txt(model), (tok.to(torch.int32),)).run_decompositions({})
mt = ct.convert(txt, inputs=None,
                convert_to='mlprogram', compute_precision=ct.precision.FLOAT16, minimum_deployment_target=ct.target.iOS17)
from coremltools.optimize.coreml import OpLinearQuantizerConfig, OptimizationConfig, linear_quantize_weights
cfg = OptimizationConfig(global_config=OpLinearQuantizerConfig(mode='linear_symmetric', dtype='int8', granularity='per_channel'))
cfg_t = OptimizationConfig(global_config=OpLinearQuantizerConfig(mode='linear_symmetric', dtype='int8', granularity='per_channel'), op_type_configs={'gather': None})
mi8 = linear_quantize_weights(mi, cfg); mt8 = linear_quantize_weights(mt, cfg_t)
ct.utils.rename_feature(mi8._spec, 'x', 'pixels'); ct.utils.rename_feature(mi8._spec, 'div', 'embedding')
ct.utils.rename_feature(mt8._spec, 't', 'tokens'); ct.utils.rename_feature(mt8._spec, 'div', 'embedding')
mi8 = ct.models.MLModel(mi8._spec, weights_dir=mi8.weights_dir, skip_model_load=True)
mt8 = ct.models.MLModel(mt8._spec, weights_dir=mt8.weights_dir, skip_model_load=True)
mi8.save('/home/claude/coreml/ClipImage.mlpackage'); mt8.save('/home/claude/coreml/ClipText.mlpackage')
print('saved')
