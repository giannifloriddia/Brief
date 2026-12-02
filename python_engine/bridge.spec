# -*- mode: python ; coding: utf-8 -*-
import os
from PyInstaller.utils.hooks import collect_all, collect_submodules


def try_collect(package):
    """collect_all() for a package that may not be installed on this platform.

    MLX only exists on Apple Silicon Macs; on Windows/Linux builds the MLX
    packages are absent from the venv (see requirements.txt environment
    markers) and collect_all('mlx') would crash the build.
    """
    try:
        return collect_all(package)
    except Exception:
        return ([], [], [])


def try_submodules(package):
    try:
        return collect_submodules(package)
    except Exception:
        return []


# Collect all data files, binaries, and hidden imports per platform.
all_datas = []
all_binaries = []
all_hiddenimports = []

# MLX stack: only present on macOS arm64 venvs.
for pkg in ('mlx', 'mlx_whisper', 'mlx_lm'):
    datas, binaries, hiddenimports = try_collect(pkg)
    all_datas += datas
    all_binaries += binaries
    all_hiddenimports += hiddenimports + try_submodules(pkg)
all_hiddenimports += try_submodules('mlx_lm.models')

# MLX's Metal kernel library is a loose data file PyInstaller misses.
try:
    import mlx
    mlx_metallib_path = os.path.join(mlx.__path__[0], 'lib', 'mlx.metallib')
    if os.path.exists(mlx_metallib_path):
        all_datas.append((mlx_metallib_path, '.'))
except ImportError:
    pass

# Cross-platform engines and shared dependencies.
# imageio_ffmpeg bundles its own ffmpeg binary as package data that must be collected.
for pkg in ('faster_whisper', 'llama_cpp', 'huggingface_hub', 'imageio_ffmpeg'):
    datas, binaries, hiddenimports = try_collect(pkg)
    all_datas += datas
    all_binaries += binaries
    all_hiddenimports += hiddenimports

all_hiddenimports += [
    'imageio_ffmpeg',
    'imageio_ffmpeg._utils',
    'requests',
    'urllib3',
    'certifi',
    'charset_normalizer',
    'idna',
    'tqdm',
    'regex',
    'safetensors',
    'tokenizers',
    'sentencepiece',
    'numpy',
]

a = Analysis(
    ['bridge.py'],
    pathex=[],
    binaries=all_binaries,
    datas=all_datas,
    hiddenimports=all_hiddenimports,
    hookspath=[],
    hooksconfig={},
    runtime_hooks=[],
    excludes=[],
    noarchive=False,
    optimize=0,
)
pyz = PYZ(a.pure)

exe = EXE(
    pyz,
    a.scripts,
    [],
    exclude_binaries=True,
    name='bridge',
    debug=False,
    bootloader_ignore_signals=False,
    strip=False,
    upx=True,
    console=True,
    disable_windowed_traceback=False,
    argv_emulation=False,
    target_arch=None,
    codesign_identity=None,
    entitlements_file=None,
)
coll = COLLECT(
    exe,
    a.binaries,
    a.datas,
    strip=False,
    upx=True,
    upx_exclude=[],
    name='bridge',
)
