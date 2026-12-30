# Makes iosApp/Cairn/Models/FaceRecognize.mlpackage (AuraFace, weights int8 per channel) and FaceDetect.mlpackage (YuNet)
# from the same ONNX files Android uses, through onnx2torch. Run in a venv with torch, onnx2torch and coremltools 9.
import torch, numpy as np, onnx, onnxruntime as ort, coremltools as ct
from onnx2torch import convert
from coremltools.optimize.coreml import OpLinearQuantizerConfig, OptimizationConfig, linear_quantize_weights
def go(src, shape, name, inname, quant):
    tm = convert(onnx.load(src)).eval()
    # YuNet's two Resize nodes are a plain nearest x2 upsample; onnx2torch's dynamic Resize does not export.
    class Up2(torch.nn.Module):
        def forward(self, x, *rest): return torch.nn.functional.interpolate(x, scale_factor=2.0, mode='nearest')
    for n, mod in list(tm.named_children()):
        if n.startswith('Resize_'): setattr(tm, n, Up2())
    # Reshapes read their target from a tensor (data-dependent for export): fix each to the shape it makes at 640 x 640.
    shapes = {}
    hooks = [mod.register_forward_hook(lambda mod, i, o, n=n: shapes.__setitem__(n, tuple(o.shape)))
             for n, mod in tm.named_children() if n.startswith('Reshape_')]
    with torch.no_grad(): tm(torch.zeros(*shape))
    for h in hooks: h.remove()
    class Fixed(torch.nn.Module):
        def __init__(self, to): super().__init__(); self.to = to
        def forward(self, x, *rest): return x.reshape(self.to)
    for n, to in shapes.items(): setattr(tm, n, Fixed(to))
    x = torch.rand(*shape) * (255 if name == 'FaceDetect' else 2) - (0 if name == 'FaceDetect' else 1)
    with torch.no_grad(): ref = tm(x)
    s = ort.InferenceSession(src); o = s.run(None, {s.get_inputs()[0].name: x.numpy()})
    refs = ref if isinstance(ref, (list, tuple)) else [ref]
    print(name, 'torch vs onnx max diff', max(float(np.abs(a.numpy() - b).max()) for a, b in zip(refs, o)))
    ep = torch.export.export(tm, (x,)).run_decompositions({})
    mm = ct.convert(ep, convert_to='mlprogram', compute_precision=ct.precision.FLOAT16, minimum_deployment_target=ct.target.iOS17)
    if quant:
        mm = linear_quantize_weights(mm, OptimizationConfig(global_config=OpLinearQuantizerConfig(mode='linear_symmetric', dtype='int8', granularity='per_channel')))
    spec = mm._spec
    ct.utils.rename_feature(spec, spec.description.input[0].name, inname)
    # Each Core ML output takes the name of the ONNX output with its shape; outputs of equal shape keep their order.
    # Any shape left unmatched stops the export, so a reordered output can never be saved under another's name.
    onnx_outs = [(n.name if n.name[0].isalpha() else 'embedding', tuple(a.shape)) for n, a in zip(s.get_outputs(), o)]
    used, pairs = set(), []
    for out in spec.description.output:
        got = tuple(int(d) for d in out.type.multiArrayType.shape)
        if not got: raise SystemExit(f'{name}: Core ML output {out.name} has no shape')
        k = next((k for k, (_, sh) in enumerate(onnx_outs) if k not in used and sh == got), None)
        if k is None: raise SystemExit(f'{name}: no ONNX output of shape {got} for Core ML output {out.name}')
        used.add(k); pairs.append((out.name, onnx_outs[k][0], got))
    if len(used) != len(onnx_outs):
        raise SystemExit(f'{name}: ONNX outputs left unmatched: {[onnx_outs[k] for k in range(len(onnx_outs)) if k not in used]}')
    for old, new, got in pairs: print(name, 'output', old, '->', new, got)
    for old, new, _ in pairs: ct.utils.rename_feature(spec, old, new)
    outs = [new for _, new, _ in pairs]
    ct.models.MLModel(spec, weights_dir=mm.weights_dir, skip_model_load=True).save(f'/home/claude/coreml/{name}.mlpackage')
    print(name, 'saved; outputs', outs)
go('/home/claude/aura/glintr100.onnx', (1, 3, 112, 112), 'FaceRecognize', 'data', True)
go('/home/claude/aura/yunet.onnx', (1, 3, 640, 640), 'FaceDetect', 'input', False)
