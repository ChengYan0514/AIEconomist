"""Verify and install optional patches against the source in the pinned image."""
import hashlib
import importlib
from importlib.abc import Loader, MetaPathFinder
from importlib.machinery import PathFinder
import json
import os
from dataclasses import asdict, dataclass
from pathlib import Path
import sys

OUTPUT = "mineru.parser.task_outputs"
WINDOW = "mineru.backend.analysis.pdf.window"
IMAGE = "docvortex.foundation._image_numeric"
TARGETS = {
    OUTPUT: ("e945dd366253ffadbd929b04b984c6ffb8fca7ed709b0b949a19c24365f75de7", "build_task_output"),
    WINDOW: ("655e823dd4002173e7740775d6f67296e24f6520d6b9e7b8c23e795baf4ac535", "_prepare_pdf_window"),
    IMAGE: ("e7840f2462d5f0c2a2027c98298df1c9acd760580c3e5d27fa284de53369db4a", "resize_image"),
}


def boolean(env, key):
    value = env.get(key, "0")
    if value not in {"0", "1"}:
        raise ValueError(f"{key} must be 0 or 1")
    return value == "1"


@dataclass(frozen=True)
class Options:
    compact_json: bool = False
    zip_stored: bool = False
    output_whitelist: bool = False
    opencv_resize: bool = False
    layout_batch: int = 0

    @classmethod
    def read(cls, env):
        layout = env.get("MINERU_PATCH_LAYOUT_BATCH", "0")
        if layout not in {"0", "1", "2", "3", "4", "5", "6", "7", "8"}:
            raise ValueError("MINERU_PATCH_LAYOUT_BATCH must be 0–8")
        return cls(boolean(env, "MINERU_PATCH_COMPACT_JSON"), boolean(env, "MINERU_PATCH_ZIP_STORED"),
                   boolean(env, "MINERU_PATCH_OUTPUT_WHITELIST"), boolean(env, "MINERU_PATCH_OPENCV_RESIZE"),
                   int(layout))


def digest(data):
    return hashlib.sha256(data).hexdigest()


def fingerprint(options):
    payload = {"options": asdict(options), "patch_source": digest(Path(__file__).read_bytes())}
    return digest(json.dumps(payload, sort_keys=True, separators=(",", ":")).encode())


def verify(options, expected):
    actual = fingerprint(options)
    if (expected or options != Options()) and expected != actual:
        raise ValueError(f"MinerU patch fingerprint mismatch (expected {expected or 'unset'}, actual {actual})")
    return actual


def replacements(options):
    output = []
    if options.compact_json:
        output.extend([
            ('exported.to_json().encode(', 'json.dumps(exported.to_dict(), ensure_ascii=False, separators=(",", ":")).encode('),
            ('ensure_ascii=False, indent=2', 'ensure_ascii=False, separators=(",", ":")'),
        ])
    if options.zip_stored:
        output.append(("zipfile.ZIP_DEFLATED", "zipfile.ZIP_STORED"))
    if options.output_whitelist:
        output.append(('    if "docx" in formats:', '    entries.pop("middle_json.json", None)\n    if "docx" in formats:'))
    result = {OUTPUT: output} if output else {}
    if options.layout_batch:
        result[WINDOW] = [("min(8, BATCH_RATIO * LAYOUT_BASE_BATCH_SIZE)", str(options.layout_batch))]
    if options.opencv_resize:
        result[IMAGE] = [(
            '        result = array.copy()\n    else:\n        native = get_native()',
            '        result = array.copy()\n'
            '    elif interpolation == "linear" and scale is None:\n'
            '        import cv2\n'
            '        return np.ascontiguousarray(cv2.resize(array, size, interpolation=cv2.INTER_LINEAR))\n'
            '    else:\n        native = get_native()',
        )]
    return result


class PatchLoader(Loader):
    def __init__(self, spec, edits, signature):
        self.spec = spec
        self.edits = edits
        self.origin = f"{spec.origin} [paperflow:{signature}]"

    def create_module(self, spec):
        return None

    def exec_module(self, module):
        path = Path(self.spec.origin)
        raw = path.read_bytes()
        expected, function_name = TARGETS[module.__name__]
        if "dist-packages" not in path.parts or digest(raw) != expected:
            raise ImportError(f"Unexpected MinerU patch target: {path}")
        source = raw.decode("utf-8")
        for old, new in self.edits:
            if source.count(old) != 1:
                raise ImportError(f"Unexpected MinerU patch context in {path}")
            source = source.replace(old, new, 1)
        exec(compile(source, self.origin, "exec", dont_inherit=True), module.__dict__)
        function = getattr(module, function_name, None) if function_name else None
        if function_name and function.__code__.co_filename != self.origin:
            raise ImportError(f"Unexpected function origin for {module.__name__}.{function_name}")
        module.__paperflow_patch_origin__ = self.origin


class PatchFinder(MetaPathFinder):
    def __init__(self, edits, signature):
        self.edits = edits
        self.signature = signature

    def find_spec(self, fullname, path=None, target=None):
        if fullname not in self.edits:
            return None
        spec = PathFinder.find_spec(fullname, path)
        if spec is None or not spec.origin:
            raise ImportError(f"Missing MinerU patch source for {fullname}")
        spec.loader = PatchLoader(spec, self.edits[fullname], self.signature)
        return spec


def install(options, signature):
    edits = replacements(options)
    if set(edits).intersection(sys.modules):
        raise ImportError("MinerU patch target was loaded before the startup wrapper")
    sys.meta_path.insert(0, PatchFinder(edits, signature))
    for name in edits:
        module = importlib.import_module(name)
        loader = module.__spec__.loader
        if not isinstance(loader, PatchLoader) or module.__paperflow_patch_origin__ != loader.origin:
            raise ImportError(f"MinerU patch loader could not verify {name}")
        print(f"Patched {name} from {loader.origin}", flush=True)
    if options.opencv_resize:
        importlib.import_module("cv2")


if __name__ == "__main__":
    print(fingerprint(Options.read(os.environ)))
