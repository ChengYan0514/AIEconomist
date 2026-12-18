"""Explicit Python entry point. Interpreter startup keeps the image's sitecustomize."""
import os
import runpy
import shutil
import sys

from .patches import Options, install, verify


def main():
    role, command, *args = sys.argv[1:]
    options = Options.read(os.environ)
    signature = verify(options, os.environ.get("MINERU_PATCH_FINGERPRINT", ""))
    if role == "worker":
        install(options, signature)
    executable = shutil.which(command)
    if executable is None:
        raise ValueError(f"Missing MinerU command: {command}")
    print(f"Starting {role} with patch configuration {signature}", flush=True)
    sys.argv = [executable, *args]
    runpy.run_path(executable, run_name="__main__")


if __name__ == "__main__":
    main()
