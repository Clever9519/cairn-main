#!/usr/bin/env python3
"""Makes the iPhone's page-corner model from Android's, so both phones look for a page with the same network.

    pip install onnx onnxruntime coremltools numpy      (a scratch folder's venv is enough; nothing of it ships)
    python3 -I tools/make_corners_mlmodel.py

Reads   androidApp/src/main/assets/scan/corners.onnx   (vendored, MIT, docs/licenses/corners-model-NOTICE.txt)
Writes  iosApp/Cairn/Models/Corners.mlmodel          (the same weights for Core ML, which is part of iOS)

Only operators this one network uses are translated; anything else stops the script. Core ML runs on Apple devices only,
so the result is checked twice: here, by reading the written file back and running its layers one by one in numpy against
ONNX Runtime, and on the phone, where `CoreMlCorners` shows the model a drawn page and a blank wall before it trusts it.
"""
import pathlib
import sys

import coremltools as ct
import numpy as np
import onnx
import onnxruntime as ort
from coremltools.converters.mil import Builder as mb
from onnx import helper, numpy_helper, shape_inference

ROOT = pathlib.Path(__file__).resolve().parent.parent
SOURCE = ROOT / "androidApp/src/main/assets/scan/corners.onnx"
MODEL = ROOT / "iosApp/Cairn/Models/Corners.mlmodel"
SIDE = 224


def resized(x, at, scales, was):
    assert at["mode"] == b"linear" and at["coordinate_transformation_mode"] == b"half_pixel", at
    assert scales[:2] == [1.0, 1.0], scales
    # Half-pixel linear stretching by a fixed table, one matrix for each direction: Core ML's own resize has several
    # meanings of "corner", and which one an older chip uses cannot be checked here.
    for axis, s in ((2, scales[2]), (3, scales[3])):
        if s == 1.0:
            continue
        n = was[axis]
        m = int(np.floor(n * s))
        table = np.zeros((n, m), np.float32)
        for o in range(m):
            c = (o + 0.5) / s - 0.5
            lo = int(np.floor(c))
            for k, w in ((lo, 1 - (c - lo)), (lo + 1, c - lo)):
                table[min(max(k, 0), n - 1), o] += w
        if axis == 3:
            x = mb.matmul(x=x, y=table)
        else:
            x = mb.transpose(x=mb.matmul(x=mb.transpose(x=x, perm=[0, 1, 3, 2]), y=table), perm=[0, 1, 3, 2])
    return x


def translate(graph):
    known = {t.name: numpy_helper.to_array(t) for t in graph.initializer}
    rank = {v.name: len(v.type.tensor_type.shape.dim) for v in list(graph.value_info) + list(graph.input) + list(graph.output)}
    shape = {v.name: [d.dim_value for d in v.type.tensor_type.shape.dim] for v in graph.value_info}

    @mb.program(input_specs=[mb.TensorSpec(shape=(1, SIDE, SIDE, 3))], opset_version=ct.target.iOS13)
    def program(input):
        made = {"input": input}

        def value(name):
            if name in made:
                return made[name]
            a = known[name]
            return a.astype(np.float32) if a.dtype.kind == "f" else a

        def ints(name):
            return [int(v) for v in np.atleast_1d(known[name])]

        for node in graph.node:
            at = {a.name: helper.get_attribute_value(a) for a in node.attribute}
            names = [n for n in node.input]
            out = node.output[0]
            kind = node.op_type
            if kind == "Transpose":
                r = mb.transpose(x=value(names[0]), perm=list(at["perm"]))
            elif kind == "Conv":
                pads = list(at.get("pads", [0, 0, 0, 0]))
                more = {"bias": value(names[2])} if len(names) > 2 and names[2] else {}
                r = mb.conv(
                    x=value(names[0]), weight=value(names[1]), strides=list(at.get("strides", [1, 1])),
                    dilations=list(at.get("dilations", [1, 1])), groups=int(at.get("group", 1)), pad_type="custom",
                    pad=[pads[0], pads[2], pads[1], pads[3]], **more,
                )
            elif kind == "Clip":
                r = mb.clip(x=value(names[0]), alpha=float(known[names[1]]), beta=float(known[names[2]]))
            elif kind in ("Add", "Mul", "Min", "Max"):
                op = {"Add": mb.add, "Mul": mb.mul, "Min": mb.minimum, "Max": mb.maximum}[kind]
                r = op(x=value(names[0]), y=value(names[1]))
            elif kind == "Relu":
                r = mb.relu(x=value(names[0]))
            elif kind == "Sigmoid":
                r = mb.sigmoid(x=value(names[0]))
            elif kind == "Pad":
                p = ints(names[1])
                n = len(p) // 2
                assert len(names) < 3 or not names[2] or float(known[names[2]]) == 0.0
                assert p[:n - 2] == [0] * (n - 2) and p[n:-2] == [0] * (n - 2), p
                r = mb.pad(x=value(names[0]), pad=[p[n - 2], p[2 * n - 2], p[n - 1], p[2 * n - 1]], mode="constant", constant_val=0.0)
            elif kind == "Reshape":
                r = mb.reshape(x=value(names[0]), shape=ints(names[1]))
            elif kind == "Squeeze":
                r = mb.squeeze(x=value(names[0]), axes=ints(names[1]))
            elif kind == "Unsqueeze":
                r = mb.expand_dims(x=value(names[0]), axes=ints(names[1]))
            elif kind == "Concat":
                r = mb.concat(values=[value(n) for n in names], axis=int(at["axis"]))
            elif kind == "GlobalAveragePool":
                r = mb.reduce_mean(x=value(names[0]), axes=[2, 3], keep_dims=True)
            elif kind == "ReduceMean":
                r = mb.reduce_mean(x=value(names[0]), axes=[int(a) for a in at["axes"]], keep_dims=bool(at.get("keepdims", 1)))
            elif kind == "Softmax":
                r = mb.softmax(x=value(names[0]), axis=int(at.get("axis", -1)))
            elif kind == "MatMul":
                r = mb.matmul(x=value(names[0]), y=value(names[1]))
            elif kind == "Gemm":
                assert not at.get("transA", 0) and at.get("alpha", 1.0) == 1.0 and at.get("beta", 1.0) == 1.0
                w = known[names[1]].astype(np.float32)
                r = mb.linear(x=value(names[0]), weight=w if at.get("transB", 0) else w.T, bias=known[names[2]].astype(np.float32))
            elif kind == "Resize":
                r = resized(value(names[0]), at, [float(s) for s in known[names[2]]], shape[names[0]])
            else:
                sys.exit(f"{kind} is not translated")
            made[out] = r
        coords = mb.identity(x=made["coords"], name="coords")
        score = mb.identity(x=made["score_logit"], name="score_logit")
        return coords, score

    return program


def page():
    """The drawn page and the wall that the phone shows the model too: `CornerSelfTest.picture` draws the same."""
    px = np.zeros((SIDE, SIDE, 3), np.float32)
    px[:] = (110, 100, 92)
    px[40:190, 60:165] = (236, 234, 230)
    for r in range(55, 180, 9):
        px[r:r + 3, 70:155] = 90
    return px


def wall():
    px = np.zeros((SIDE, SIDE, 3), np.float32)
    px[:] = (222, 218, 209)
    return px


def ready(rgb):
    mean = np.array([0.485, 0.456, 0.406], np.float32)
    std = np.array([0.229, 0.224, 0.225], np.float32)
    return ((rgb / 255 - mean) / std)[None].astype(np.float32)


def run_saved(path, x):
    """The saved file's layers, one by one, by Core ML's own description of each (NeuralNetwork.proto), in numpy."""
    spec = ct.utils.load_spec(str(path))
    have = {"input": x}

    def weights(w, *dims):
        return np.array(w.floatValue, np.float32).reshape(dims)

    def border(amounts):
        return [(b.startEdgeSize, b.endEdgeSize) for b in amounts.borderAmounts]

    def conv(layer, a):
        c = layer.convolution
        assert not c.isDeconvolution
        kh, kw = c.kernelSize
        sh, sw = list(c.stride) or [1, 1]
        assert (list(c.dilationFactor) or [1, 1]) == [1, 1]
        groups = c.nGroups or 1
        w = weights(c.weights, c.outputChannels, c.kernelChannels, kh, kw)
        which = c.WhichOneof("ConvolutionPaddingType")
        assert which == "valid", which
        a = np.pad(a, [(0, 0), (0, 0)] + (border(c.valid.paddingAmounts) or [(0, 0), (0, 0)]))
        view = np.lib.stride_tricks.sliding_window_view(a, (kh, kw), axis=(2, 3))[:, :, ::sh, ::sw]
        n, ch, oh, ow = view.shape[:4]
        view = view.reshape(n, groups, ch // groups, oh, ow, kh, kw)
        w = w.reshape(groups, c.outputChannels // groups, c.kernelChannels, kh, kw)
        out = np.einsum("ngcxyhw,gochw->ngoxy", view, w, optimize=True).reshape(n, -1, oh, ow)
        return out + weights(c.bias, 1, -1, 1, 1) if c.hasBias else out

    for layer in spec.neuralNetwork.layers:
        kind = layer.WhichOneof("layer")
        v = [have[n] for n in layer.input]
        p = getattr(layer, kind)
        if kind == "convolution":
            r = conv(layer, v[0])
        elif kind == "clip":
            r = np.clip(v[0], p.minVal, p.maxVal)
        elif kind == "loadConstantND":
            r = weights(p.data, *p.shape)
        elif kind == "transpose":
            r = v[0].transpose([int(a) for a in p.axes])
        elif kind == "reshapeStatic":
            r = v[0].reshape([int(a) for a in p.targetShape])
        elif kind == "rankPreservingReshape":
            r = v[0].reshape([int(a) for a in p.targetShape])
        elif kind == "add":
            r = v[0] + (v[1] if len(v) > 1 else p.alpha)
        elif kind == "multiply":
            r = v[0] * (v[1] if len(v) > 1 else p.alpha)
        elif kind == "addBroadcastable":
            r = v[0] + v[1]
        elif kind == "multiplyBroadcastable":
            r = v[0] * v[1]
        elif kind == "minBroadcastable":
            r = np.minimum(v[0], v[1])
        elif kind == "maxBroadcastable":
            r = np.maximum(v[0], v[1])
        elif kind == "activation":
            how = p.WhichOneof("NonlinearityType")
            r = np.maximum(v[0], 0) if how == "ReLU" else 1 / (1 + np.exp(-v[0])) if how == "sigmoid" else sys.exit(how)
        elif kind == "squeeze":
            r = v[0].reshape(()) if p.squeezeAll else np.squeeze(v[0], tuple(int(a) for a in p.axes))
        elif kind == "expandDims":
            r = v[0]
            for a in sorted(int(a) for a in p.axes):
                r = np.expand_dims(r, a)
        elif kind == "padding":
            assert p.constant.value == 0
            r = np.pad(v[0], [(0, 0)] * (v[0].ndim - 2) + border(p.paddingAmounts))
        elif kind in ("concatND", "concat"):
            r = np.concatenate(v, axis=int(p.axis) if kind == "concatND" else -3)
        elif kind == "pooling":
            assert p.globalPooling and p.type == p.AVERAGE
            r = v[0].mean((2, 3), keepdims=True)
        elif kind == "reduceMean":
            r = v[0].mean(tuple(int(a) for a in p.axes), keepdims=p.keepDims)
        elif kind == "softmaxND":
            e = np.exp(v[0] - v[0].max(int(p.axis), keepdims=True))
            r = e / e.sum(int(p.axis), keepdims=True)
        elif kind == "innerProduct":
            r = v[0] @ weights(p.weights, p.outputChannels, p.inputChannels).T
            r = r + weights(p.bias, -1) if p.hasBias else r
        elif kind == "batchedMatmul":
            if len(v) == 1:
                # The table lies by columns: first dimension is the input's last.
                w = weights(p.weights, p.weightMatrixSecondDimension, p.weightMatrixFirstDimension).T
                r = v[0] @ w + (weights(p.bias, -1) if p.hasBias else 0)
            else:
                a, b = (m.swapaxes(-1, -2) if turned else m for m, turned in zip(v, (p.transposeA, p.transposeB)))
                r = a @ b
        elif kind == "copy":
            r = v[0]
        else:
            sys.exit(f"{kind} is not checked")
        have[layer.output[0]] = r
    return have["coords"].reshape(-1), have["score_logit"].reshape(-1)


def check():
    android = ort.InferenceSession(str(SOURCE))
    rng = np.random.default_rng(7)
    noisy = np.clip(page() + rng.normal(0, 25, (SIDE, SIDE, 3)), 0, 255)
    for name, picture in (("page", page()), ("wall", wall()), ("noisy page", noisy), ("noise", rng.uniform(0, 255, (SIDE, SIDE, 3)))):
        x = ready(picture)
        want, logit = android.run(None, {"input": x})
        got, score = run_saved(MODEL, x)
        off = float(np.abs(want[0] - got).max())
        print(f"{name}: corners {np.round(want[0], 4).tolist()} score {float(logit[0][0]):.3f}; off by {off:.6f} and {abs(float(logit[0][0] - score[0])):.6f}")
        if off > 0.001 or abs(float(logit[0][0] - score[0])) > 0.01:
            sys.exit("the translated model does not answer as Android's")


def main():
    source = onnx.load(str(SOURCE))
    inferred = shape_inference.infer_shapes(source, strict_mode=True)
    model = ct.convert(translate(inferred.graph), convert_to="neuralnetwork", source="milinternal")
    model.author = "scanic (MIT), DocCornerNet-CoordClass (MIT)"
    model.license = "MIT; docs/licenses/corners-model-NOTICE.txt"
    model.short_description = "Finds the four corners of a page. The same weights as Android's corners.onnx."
    MODEL.parent.mkdir(parents=True, exist_ok=True)
    model.save(str(MODEL))
    print("written", MODEL.relative_to(ROOT), MODEL.stat().st_size)
    check()


if __name__ == "__main__":
    main()
