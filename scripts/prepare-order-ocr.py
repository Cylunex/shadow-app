"""Reproduce the bundled PP-OCRv6 weights from the two official ONNX archives.

Run with Python 3.12, onnx==1.24.0, onnxruntime==1.32.0 and PyYAML==6.0.5.
Pass the directory containing the two archives listed in order-ocr/NOTICE.txt.
"""
import hashlib
import sys
import tarfile
from pathlib import Path

import onnx
import yaml
from onnx import TensorProto, helper
from onnxruntime.transformers.float16 import convert_float_to_float16

ASSETS = Path(__file__).resolve().parents[1] / "life-runtime/src/main/assets/order-ocr"


def load_archive(name, digest):
    stem = f"PP-OCRv6_{name}_onnx_infer"
    path = Path(sys.argv[1]) / f"{stem}.tar"
    if hashlib.sha256(path.read_bytes()).hexdigest() != digest:
        raise ValueError(f"Unexpected archive: {path.name}")
    with tarfile.open(path) as archive:
        def read(ext):
            return archive.extractfile(f"{stem}/inference.{ext}").read()
        return read("onnx"), yaml.safe_load(read("yml"))


def compact_recognizer(data):
    model = onnx.load_model_from_string(data)
    graph = model.graph
    scores = graph.output[0].name
    # Decode CTC on the device without copying the full time x vocabulary matrix to Java.
    graph.node.extend([
        helper.make_node("ArgMax", [scores], ["pred"], axis=2, keepdims=0),
        helper.make_node("ReduceMax", [scores], ["conf"], axes=[2], keepdims=0),
    ])
    del graph.output[:]
    graph.output.extend([
        helper.make_tensor_value_info("pred", TensorProto.INT64, ["b", "t"]),
        helper.make_tensor_value_info("conf", TensorProto.FLOAT, ["b", "t"]),
    ])
    model = onnx.version_converter.convert_version(model, 12)
    half = convert_float_to_float16(model, keep_io_types=True)
    # The converter can append Cast nodes after their consumers.
    graph = half.graph
    ready = {value.name for value in [*graph.input, *graph.initializer]} | {""}
    pending = list(graph.node)
    del graph.node[:]
    while pending:
        waiting = []
        for node in pending:
            if set(node.input) <= ready:
                graph.node.append(node)
                ready.update(node.output)
            else:
                waiting.append(node)
        if len(waiting) == len(pending):
            raise ValueError("Unresolved model inputs")
        pending = waiting
    onnx.checker.check_model(half)
    return half


if __name__ == "__main__":
    det, _ = load_archive("tiny_det", "ff6ab415b0a6e0c488550f2fb5d5046f1719848df220b2dc21b56402a65bc05d")
    rec, config = load_archive("small_rec", "d267ab077a44a0eedb1ea8f8c542d263f211de8e9d7a029bf9fcfff7e5a88fb1")
    vocabulary = config["PostProcess"]["character_dict"]
    if len(vocabulary) != 18708 or any("\n" in token for token in vocabulary):
        raise ValueError("Unexpected vocabulary")
    compact = compact_recognizer(rec)
    (ASSETS / "det.onnx").write_bytes(det)
    (ASSETS / "vocab.txt").write_text("\n".join(vocabulary) + "\n", encoding="utf-8")
    onnx.save(compact, ASSETS / "rec.onnx")
