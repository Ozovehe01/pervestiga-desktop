"""One cell of a note, on a computer: python3 pv_desktop.py <job folder> <outputs folder>.

The phone's cell.py runs it. Here is only what a computer has another way: what a cell needs is installed by uv, which
keeps one copy for all notes, and on Windows a command line is cmd's, as in Jupyter there.
"""

import importlib.util
import os
import re
import subprocess
import sys

here = os.path.dirname(os.path.abspath(__file__))
sys.path[:] = [p for p in sys.path if os.path.abspath(p or ".") != here]


def ours(name):
    """A file beside this one, under a name of its own: the note may have a cell.py too."""
    spec = importlib.util.spec_from_file_location(name if name.startswith("pv_") else f"pv_{name}", os.path.join(here, f"{name}.py"))
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


pv_capture = ours("pv_capture")
ours("pv_lacking")
cell = ours("cell")
if os.environ.get("PV_UV"):
    cell.INSTALL = [os.environ["PV_UV"], "pip", "install", "-q", "--python", sys.executable]


def words(data):
    """What a Windows program said: in UTF-8, or else in the letters of its console."""
    try:
        return data.decode("utf-8")
    except UnicodeDecodeError:
        return data.decode("oem", "replace")


def spawn(command, keep=False):
    """pv_capture._spawn, by cmd."""
    import importlib as modules

    sys.stdout.flush()
    p = subprocess.Popen(command, shell=True, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=pv_capture._shell_env())
    kept = []
    # By whole lines, and what ends without one: a letter of several bytes is never cut.
    for line in iter(p.stdout.readline, b""):
        text = words(line).replace("\r\n", "\n")
        if keep:
            kept.append(text)
        else:
            sys.stdout.write(text)
            sys.stdout.flush()
    p.wait()
    modules.invalidate_caches()
    return p.returncode, "".join(kept)


def in_this_process(command):
    """pv_capture._in_this_process: a path's own \\ stays."""
    m = re.match(r"^cd\s+([^&|\n]+)$", command)
    if m:
        os.chdir(os.path.expanduser(os.path.expandvars(m[1].strip().strip("\"'"))))
    return bool(m)


if os.name == "nt":
    pv_capture._spawn = spawn
    pv_capture._in_this_process = in_this_process

if __name__ == "__main__":
    cell.main(*sys.argv[1:3])
