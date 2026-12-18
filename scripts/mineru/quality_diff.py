"""Compare baseline and candidate MinerU default bundles for the same PDF."""
import argparse
from contextlib import contextmanager
from functools import partial
from hashlib import sha256
import json
from pathlib import Path, PurePosixPath
import re
from zipfile import BadZipFile, ZipFile

IMAGE_LINK = re.compile(r"!\[[^\]]*\]\((images/[^\s)]+)\)")
HTML_IMAGE = re.compile(r"""<img\b[^>]*\bsrc=["'](images/[^"']+)["']""", re.IGNORECASE)
IMAGE_KEYS = {"image_source", "image_path", "img_path", "image_url"}
REFERENCE_KEYS = {"anchor", "ref", "refs", "block_id", "source_block_id", "target_block_id", "parent_id",
                  "block_ref", "block_refs", "block_reference", "block_references"}


@contextmanager
def files_in(path):
    if path.is_dir():
        yield {file.relative_to(path).as_posix(): partial(file.open, "rb") for file in path.rglob("*") if file.is_file()}
    else:
        with ZipFile(path) as bundle:
            infos = [info for info in bundle.infolist() if not info.is_dir()]
            files = {info.filename: lambda info=info: bundle.open(info) for info in infos}
            if len(files) != len(infos):
                raise ValueError(f"Duplicate bundle entries in {path}")
            yield files


def sha(open_file):
    digest = sha256()
    with open_file() as file:
        while chunk := file.read(128 * 1024):
            digest.update(chunk)
    return digest.hexdigest()


def fields(value, keys, position=()):
    if isinstance(value, dict):
        for key, item in sorted(value.items()):
            if key in keys:
                yield (position + (key,), item)
            yield from fields(item, keys, position + (key,))
    elif isinstance(value, list):
        for index, item in enumerate(value):
            yield from fields(item, keys, position + (index,))


def embedded_images(contents):
    for _, value in fields(contents, IMAGE_KEYS):
        if isinstance(value, str) and value:
            yield value
    strings = [value for _, value in fields(contents, {"content"}) if isinstance(value, str)]
    for value in strings:
        yield from IMAGE_LINK.findall(value)
        yield from HTML_IMAGE.findall(value)


def snapshot(path):
    with files_in(Path(path)) as files:
        if "structured_content.json" not in files:
            raise ValueError(f"Missing structured_content.json in {path}")
        with files["structured_content.json"]() as file:
            document = json.load(file)
        pages = document["pages"]
        numbers = [page["page_idx"] for page in pages]
        if not numbers or any(type(number) is not int or number < 0 for number in numbers) or numbers != sorted(set(numbers)):
            raise ValueError(f"Missing, unordered or duplicate page indices in {path}")
        ordered = [(page["page_idx"], block) for page in pages for block in page["blocks"]]
        references = sorted(set(embedded_images(document)))
        missing = [name for name in references
                   if name not in files or not name.startswith("images/") or ".." in PurePosixPath(name).parts]
        return {
            "pages": numbers,
            "reading order": [(page, block["type"], block.get("bbox"), block.get("content")) for page, block in ordered],
            "text": [(page, block.get("content"), block.get("captions"), block.get("footnotes"))
                     for page, block in ordered if block["type"] != "table"],
            "tables": [(page, block) for page, block in ordered if block["type"] == "table"],
            "images": (references, {name: sha(open_file) for name, open_file in sorted(files.items())
                                    if name.startswith("images/")}),
            "block references": list(fields(document, REFERENCE_KEYS)),
            "structured blocks": ordered,
            "missing": missing,
        }


def compare(baseline, candidate):
    left, right = snapshot(baseline), snapshot(candidate)
    differences = [f"{field} differ" for field in left if field != "missing" and left[field] != right[field]]
    for label, result in (("baseline", left), ("candidate", right)):
        differences.extend(f"{label} missing image {name}" for name in result["missing"])
    return differences


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path, help="baseline zip or unpacked bundle directory")
    parser.add_argument("candidate", type=Path, help="candidate zip or unpacked bundle directory")
    args = parser.parse_args()
    try:
        differences = compare(args.baseline, args.candidate)
    except (OSError, ValueError, TypeError, KeyError, BadZipFile) as error:
        parser.exit(2, f"{error}\n")
    for difference in differences:
        print(difference)
    if differences:
        raise SystemExit(1)
    print("MinerU output parity verified")


if __name__ == "__main__":
    main()
