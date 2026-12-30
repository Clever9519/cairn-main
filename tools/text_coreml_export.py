# Makes TextFind.mlpackage and TextRead.mlpackage for the iPhone from the two files Android's text reading downloads
# (PP-OCRv6 small, Apache 2.0): text_det.onnx and text_rec.onnx, the very same weights.
#
#   python3 -I text_coreml_export.py <folder with the two .onnx files> <folder to write to>
#
# Needs numpy, onnx, onnxruntime, torch and coremltools 9 (made with numpy 2.2.6, onnx 1.24.0, torch 2.7.0, coremltools 9.0); no
# onnx2torch: the networks are rebuilt here node by node. Under 3 GB of memory. The same versions give the same bytes.
#
# What differs from Android's files, and why:
# - Android rounds each layer's input to 256 steps while it runs (ONNX Runtime's dynamic quantization); here the numbers
#   stay as they are (half precision). The 8-bit weights are the same codes, so nothing is trained or rounded again.
# - Core ML wants a few fixed sizes (ROOMS), Android's take any. So a picture is put at the top left of the next size up
#   and the rest filled with PAD, which no pixel can be. The network finds the picture's edge from it, puts zeros past the
#   edge before every step that looks at neighbours, takes its means over the picture alone and lets no place outside it be
#   attended to: it gives for the picture what it gives without the extra room (checked below, for every room).
# - A softmax over the characters and the sigmoid stay inside, as in Android's files. The characters are in the reader's
#   own metadata, as in Android's.
import hashlib, json, os, shutil, struct, sys, uuid
import numpy as np, onnx, torch, torch.nn.functional as F
from onnx import helper, numpy_helper

PAD = -3.0
ROOMS = {'det': [(960, 960), (1920, 1440), (1440, 1920), (1920, 1920)], 'rec': [(48, 320), (48, 640), (48, 1280), (48, 3200)]}
NAMES = {'det': ('text_det.onnx', 'TextFind', 'found'), 'rec': ('text_rec.onnx', 'TextRead', 'scores')}
SHA = {'det': 'd1de8192b9c8c0e68a4c341605604b76b7c18d15b0e6167624f49e1e484f7cdb', 'rec': '63265309acf16501b70911a08e5cb177b98e405b8c5e5b6b34ebe1721fc841b2'}


class Net(torch.nn.Module):
    """One of the two networks. masked=False: as the ONNX file, for any size; True: with room around the picture."""

    def __init__(self, path, masked=True):
        super().__init__()
        g = onnx.load(path).graph
        self.masked = masked
        init = {t.name: numpy_helper.to_array(t) for t in g.initializer}
        self.ints = {k: v for k, v in init.items() if v.dtype != np.float32}
        self.alias, self.steps, self.codes, self.param = {}, [], {}, {}
        real = lambda n: self.alias.get(n, n)

        def weight(name, a):
            n = f'w{len(self.param)}'
            self.param['$' + name] = n
            self.register_buffer(n, torch.from_numpy(np.array(a, np.float32)))
            return '$' + name
        quantized = {}
        for n in g.node:
            a = {x.name: helper.get_attribute_value(x) for x in n.attribute}
            i, o, t = [real(x) for x in n.input], n.output[0], n.op_type
            if t in ('Identity', 'Cast'):
                self.alias[o] = i[0]
            elif t == 'DynamicQuantizeLinear':
                quantized[o] = i[0]
                self.alias[n.output[1]] = 'SCALE'
            elif t in ('ConvInteger', 'MatMulInteger'):
                name = i[1].removesuffix('_quantized')
                q, z, s = init[i[1]], int(init[i[3]]), np.float32(init[name + '_scale'])
                w = weight(name, (q.astype(np.float32) - z) * s)
                self.codes[self.param[w]] = (q, z, float(s))
                self.steps.append((t.removesuffix('Integer'), [quantized[i[0]], w], o, a))
            elif t == 'Mul' and 'SCALE' in i:
                self.alias[o] = 'SCALES'
            elif t == 'Mul' and i[1] == 'SCALES':
                self.alias[o] = i[0]
            else:
                for x in i:
                    if x in init and init[x].dtype == np.float32 and '$' + x not in self.param:
                        weight(x, init[x])
                self.steps.append((t, [('$' + x) if x in init else x for x in i], o, a))
        self.out = real(g.output[0].name)
        # Only where to cut and how to reshape: worked out from the shapes themselves instead.
        shapes = set()
        keep = []
        for t, i, o, a in self.steps:
            of_shape = lambda n: n in shapes or (n.startswith('$') and n not in self.param)
            if t == 'Shape' or all(of_shape(n) for n in i) or of_shape(i[0]):
                shapes.add(o)
            else:
                keep.append((t, i, o, a))
        self.steps = self.norms(keep, weight)
        self.last = {n: k for k, s in enumerate(self.steps) for n in s[1]}

    def norms(self, steps, weight):
        """Nine steps that are one layer norm become one: Core ML has its own, safer in half precision than a square root of squares."""
        of = {o: (t, i, o, a) for t, i, o, a in steps}
        after = {i[0]: (t, i, o, a) for t, i, o, a in steps}
        gone, new = set(), {}
        for t, i, o, a in steps:
            if t == 'Sqrt':
                plus = of[i[0]]
                square = of[of[plus[1][0]][1][0]]
                minus = of[square[1][0]]
                divide = next(s for s in steps if s[0] == 'Div' and s[1][1] == o)
                times = after[divide[2]]
                add = after[times[2]]
                chain = [of[minus[1][1]], minus, square, of[plus[1][0]], plus, (t, i, o, a), divide, times, add]
                if [s[0] for s in chain] != ['ReduceMean', 'Sub', 'Pow', 'ReduceMean', 'Add', 'Sqrt', 'Div', 'Mul', 'Add'] or divide[1][0] != minus[2]:
                    raise SystemExit('not a layer norm')
                gone |= {s[2] for s in chain}
                new[add[2]] = ('LayerNorm', [minus[1][0], times[1][1], add[1][1]], add[2], {'epsilon': float(getattr(self, self.param[plus[1][1]]))})
        return [new.get(s[2], s) for s in steps if s[2] in new or s[2] not in gone]

    def forward(self, x):
        v, M = {}, {}
        if self.masked:
            m = torch.clamp(x[:, :1] - PAD, 0., 1.)
            if x.shape[2] == 48:
                m = m[:, :, :1]       # a line has room only at its end
            x = x * m
            M['x'] = m
        v['x'] = x
        halves = {}

        def halved(m, sh, sw):       # a place of the next level is in the picture when its first pixel is
            k = (id(m), sh, sw)
            if k not in halves:
                halves[k] = (F.max_pool2d(m, (sh, sw), (sh, sw), ceil_mode=bool(m.shape[2] % sh or m.shape[3] % sw)), m)
            return halves[k][0]
        get = lambda n: getattr(self, self.param[n]) if n in self.param else v[n]
        for k, (t, i, o, a) in enumerate(self.steps):
            m = next((M[n] for n in i if n in M), None)
            rm, y = m, get(i[0])
            if t == 'Conv':
                w, st = get(i[1]), a.get('strides', [1, 1])
                kh, kw = w.shape[2:]
                if m is not None and max(kh, kw) > 1:
                    y = y * m
                p = tuple(a.get('pads', [0, 0])[:2])
                if a.get('auto_pad', b'') == b'SAME_UPPER':
                    y, p = F.pad(y, (0, kw - 1, 0, kh - 1)), (0, 0)
                r = F.conv2d(y, w, None, stride=tuple(st), padding=p, groups=a['group'])
                if m is not None and tuple(st) != (1, 1):
                    rm = halved(m, st[0] if m.shape[2] > 1 else 1, st[1])
            elif t == 'ConvTranspose':
                r = F.conv_transpose2d(y, get(i[1]), stride=2)
                rm = None if m is None else F.interpolate(m, scale_factor=2., mode='nearest')
            elif t == 'MatMul':
                r = torch.matmul(y, get(i[1]))
            elif t in ('Add', 'Mul', 'Div'):
                z = get(i[1])
                r = y + z if t == 'Add' else y * z if t == 'Mul' else y / z
            elif t == 'HardSigmoid':
                r = torch.clamp(y * a['alpha'] + a['beta'], 0., 1.)
            elif t in ('Relu', 'Erf', 'Sigmoid'):
                r = getattr(torch, t.lower())(y)
            elif t == 'MaxPool':         # after a relu, so the zeros past the edge never win
                r = F.max_pool2d(F.pad(y if m is None else y * m, (0, 1, 0, 1)), 2, 1)
            elif t == 'LayerNorm':
                r = F.layer_norm(y, y.shape[-1:], get(i[1]), get(i[2]), a['epsilon'])
            elif t in ('GlobalAveragePool', 'ReduceMean'):
                r = y.mean((2, 3), keepdim=True) if m is None else (y * m).mean((2, 3), keepdim=True) / m.mean((2, 3), keepdim=True)
                rm = None
            elif t == 'Resize':
                f = float(getattr(self, self.param[i[2]])[-1])
                r = F.interpolate(y, scale_factor=f, mode='nearest')
                rm = None if m is None else F.interpolate(m, scale_factor=f, mode='nearest')
            elif t == 'Concat':
                r = torch.cat([get(n) for n in i], a['axis'])
            elif t == 'BatchNormalization':
                r = F.batch_norm(y, get(i[3]), get(i[4]), get(i[1]), get(i[2]), eps=a['epsilon'])
            elif t == 'AveragePool':
                r = F.avg_pool2d(y, (3, 2), (3, 2))
                rm = None if m is None else 1. - F.max_pool2d(1. - m, (1, 2), (1, 2))   # both of its pixels are in
            elif t == 'Softmax':
                if a['axis'] == 3 and m is not None:
                    y = y + (m - 1.) * 1e4
                r = torch.softmax(y, a['axis'])
            elif t == 'Transpose':
                r = y.permute(*a['perm'])
            elif t == 'Slice':
                r = y[int(self.ints[i[1][1:]][0])]
            elif t == 'Squeeze':
                r = y.squeeze(2) if a['axes'] == [2] else y
            elif t == 'Reshape' and i[1][1:] in self.ints:
                r = y.reshape([1] + [int(d) for d in self.ints[i[1][1:]][1:]])
            elif t == 'Reshape':         # rows of features to a list of places, and back
                r = y.reshape(1, y.shape[1], -1) if y.dim() == 4 else y.reshape(1, 1, -1, y.shape[-1])
            else:
                raise SystemExit(f'no rule for {t}')
            r = self.after(r)
            v[o] = r
            if rm is not None:
                M[o] = rm
            for n in i:                  # let go of what no later step reads
                if self.last.get(n) == k and n in v:
                    del v[n]
                    M.pop(n, None)
        return v[self.out]

    def after(self, r):
        return r


# The most a room may change any number of the result, and the most the result may lie from Android's file on average (its
# rounding to 256 steps, left out here, is most of that: the finder rounds everywhere, the reader in nine places).
ROOM_LIMIT = 1e-4
ANDROID_LIMIT = {'det': 1e-4, 'rec': 1e-5}
# Where the reader chooses another letter than Android's file, the two were this close in Android's own list (0 to 1).
LEAD_LIMIT = 0.02


def sizes(kind, h, w):
    """The pictures tried in a room: for the reader 16 neighbouring widths (each remainder by 8 twice), the 8 widest and the
    narrowest that goes there; for the finder, whose sides are always multiples of 32, 9 sizes with odd and even counts of 32."""
    if kind == 'det':
        return [(h - 32 * i, w - 32 * j) for i, j in ((0, 0), (0, 1), (1, 0), (1, 1), (2, 5), (3, 2), (4, 7), (5, 3), (7, 4))]
    below = max([r for _, r in ROOMS['rec'] if r < w], default=0)
    return [(h, k) for k in [*range(w - 44, w - 28), *range(w - 7, w + 1), below + 1 if below else 48]]


def check(net, path, kind):
    """The rebuilt network against ONNX Runtime at the picture's own size (its steps and its numbers), and each room against that."""
    import onnxruntime as ort
    options = ort.SessionOptions()
    options.enable_cpu_mem_arena = False
    options.intra_op_num_threads = 2
    s = ort.InferenceSession(path, options)
    plain = Net(path, masked=False).eval()
    r = np.random.default_rng(1)
    for h, w in ROOMS[kind]:
        far, off, letters, lead = 0.0, 0.0, 0, 0.0
        tried = sizes(kind, h, w)
        for size in tried:
            x = np.repeat(np.repeat(r.uniform(-1, 1, (1, 3, size[0] // 8 + 1, size[1] // 8 + 1)), 8, 2), 8, 3)[:, :, :size[0], :size[1]].astype(np.float32)
            room = np.full((1, 3, h, w), PAD, np.float32)
            room[:, :, :size[0], :size[1]] = x
            android = s.run(None, {'x': x})[0]
            with torch.no_grad():
                a = plain(torch.from_numpy(x)).numpy()
                b = net(torch.from_numpy(room)).numpy()
            if a.shape != android.shape:
                raise SystemExit(f'{kind} {size}: {a.shape} here, {android.shape} in Android\'s file')
            if kind == 'rec' and a.shape[1] != ((size[1] + 1) // 2 + 1) // 2 // 2:
                raise SystemExit(f'{kind} {size}: {a.shape[1]} steps, not what the app counts (TextRooms.steps)')
            b = b[:, :, :size[0], :size[1]] if kind == 'det' else b[:, :a.shape[1]]
            far = max(far, float(np.abs(a - b).max()))
            off = max(off, float(np.abs(b - android).mean()))
            if kind == 'rec':
                other = b.argmax(-1) != android.argmax(-1)
                letters += int(other.sum())
                # How far Android's own first choice was ahead of what is chosen here.
                lead = max([lead, *(android.max(-1) - np.take_along_axis(android, b.argmax(-1)[..., None], -1)[..., 0])[other].tolist()])
        print(kind, 'room', (h, w), len(tried), 'sizes from', min(tried), 'to', max(tried), '; most the room changes', far,
              '; from Android\'s file at most, on average', off, *(['; other letters', letters, ', where Android was surer of its own by at most', lead] if kind == 'rec' else []), flush=True)
        if far > ROOM_LIMIT or off > ANDROID_LIMIT[kind] or lead > LEAD_LIMIT:
            raise SystemExit('the network is not Android\'s, or the room changes the result')


def export(kind, src, out):
    import coremltools as ct
    from coremltools.optimize.coreml import OpLinearQuantizerConfig, OptimizationConfig, linear_quantize_weights
    file, name, result = NAMES[kind]
    path = os.path.join(src, file)
    if hashlib.sha256(open(path, 'rb').read()).hexdigest() != SHA[kind]:
        raise SystemExit(f'{file} is not Android\'s file')
    net = Net(path).eval()
    check(net, path, kind)
    shapes = [(1, 3, h, w) for h, w in ROOMS[kind]]
    with torch.no_grad():
        traced = torch.jit.trace(net, torch.zeros(shapes[0]), check_trace=False)
    # Left out: folding "times a sixth" into the weights before it, which would give them numbers that are not Android's.
    passes = ct.PassPipeline.DEFAULT
    passes.remove_passes({'common::fuse_conv_scale'})
    m = ct.convert(traced, pass_pipeline=passes, inputs=[ct.TensorType('x', ct.EnumeratedShapes(shapes, default=shapes[0]), dtype=np.float32)],
                   outputs=[ct.TensorType(result, dtype=np.float16)],
                   convert_to='mlprogram', compute_precision=ct.precision.FLOAT16, minimum_deployment_target=ct.target.iOS18, skip_model_load=True)
    # Android's 8-bit weights as 8-bit weights again; every other one stays in half precision, as nothing smaller exists of it.
    eight = OpLinearQuantizerConfig(mode='linear', dtype='uint8', granularity='per_tensor', weight_threshold=0)
    found = ct.optimize.coreml.get_weights_metadata(m, weight_threshold=0)
    # The converter gives weights names of its own (and may turn a matrix on its side), so each is known by its numbers.
    by = lambda w: hashlib.sha256(np.sort(np.asarray(w, np.float32).astype(np.float16).astype(np.float32).ravel() + 0).tobytes()).digest()
    ours = {by(getattr(net, n).numpy()): n for n in net.codes}
    want = {n: eight for n, w in found.items() if by(w.val) in ours}
    if len(want) != len(net.codes):
        raise SystemExit(f'{len(want)} of {len(net.codes)} 8-bit weights found: {sorted(found)[:12]}')
    m = linear_quantize_weights(m, OptimizationConfig(op_name_configs=want))
    same_codes(m, net)
    m.author = 'PaddleOCR (PP-OCRv6 small), converted for Cairn'
    m.license = 'Apache License 2.0'
    m.short_description = {'det': 'Finds lines of text in a picture.', 'rec': 'Reads one line of text.'}[kind]
    m.version = SHA[kind][:8]
    if kind == 'rec':
        chars = next(p.value for p in onnx.load(path).metadata_props if p.key == 'character')
        m.user_defined_metadata['character'] = '\n'.join(c for c in (l.removesuffix('\r') for l in chars.split('\n')) if c)
    folder = os.path.join(out, name + '.mlpackage')
    shutil.rmtree(folder, ignore_errors=True)
    m.save(folder)
    settle(folder, name)
    for part, of in (('Manifest.json', 'Manifest.json'), ('model.mlmodel', 'Data/com.apple.CoreML/model.mlmodel'), ('weight.bin', 'Data/com.apple.CoreML/weights/weight.bin')):
        to = os.path.join(out, f'{name}.{part}')
        shutil.copyfile(os.path.join(folder, of), to)
        b = open(to, 'rb').read()
        print(f'{name}.{part} {len(b)} {hashlib.sha256(b).hexdigest()}')


def same_codes(m, net):
    """Every 8-bit weight in the package is Android's own code and zero, number for number; its scale is set to Android's."""
    blob = open(os.path.join(m.weights_dir, 'weight.bin'), 'rb').read()
    f = m._spec.mlProgram.functions['main']
    left = dict(net.codes)
    for op in f.block_specializations[f.opset].operations:
        if op.type != 'constexpr_blockwise_shift_scale':
            continue
        of = lambda n: op.inputs[n].arguments[0].value
        data = of('data')
        shape = [d.constant.size for d in data.type.tensorType.dimensions]
        size, at = struct.unpack('<QQ', blob[data.blobFileValue.offset + 8:data.blobFileValue.offset + 24])
        got = np.frombuffer(blob, np.uint8, size, at).reshape(shape)
        zero = of('offset').immediateValue.tensor.bytes.values[0]
        name = next(n for n, (q, z, s) in left.items() if z == zero and (np.array_equal(q, got) or q.ndim == 2 and np.array_equal(q.T, got)))
        of('scale').immediateValue.tensor.bytes.values = np.float16(left.pop(name)[2]).tobytes()
    if left:
        raise SystemExit(f'{len(left)} 8-bit weights are not Android\'s')


def settle(folder, name):
    """Core ML's packages carry two made-up ids, new each time, the day, and maps in any order: fixed, so a second run gives the same files."""
    import coremltools as ct
    at = os.path.join(folder, 'Manifest.json')
    text = open(at).read()
    for k, old in enumerate(sorted(json.loads(text)['itemInfoEntries'], key=lambda i: json.loads(text)['itemInfoEntries'][i]['path'])):
        text = text.replace(old, str(uuid.uuid5(uuid.NAMESPACE_URL, f'cairn/{name}/{k}')).upper())
    entries = json.loads(text)
    entries['itemInfoEntries'] = dict(sorted(entries['itemInfoEntries'].items()))
    open(at, 'w').write(json.dumps(entries, indent=4) + '\n')
    model = os.path.join(folder, 'Data/com.apple.CoreML/model.mlmodel')
    spec = ct.proto.Model_pb2.Model()
    spec.ParseFromString(open(model, 'rb').read())
    spec.description.metadata.userDefined.pop('com.github.apple.coremltools.conversion_date', None)
    open(model, 'wb').write(spec.SerializeToString(deterministic=True))


if __name__ == '__main__':
    torch.manual_seed(0)
    torch.set_num_threads(2)
    src, out = sys.argv[1:3]
    os.makedirs(out, exist_ok=True)
    for kind in sys.argv[3:] or ('det', 'rec'):
        export(kind, src, out)
